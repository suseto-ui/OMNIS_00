#!/usr/bin/env python3
"""
O.M.N.I.S. APEX v4.6.0-GA — HNSW EXPLAIN (ANALYZE, BUFFERS) Verification Gate.

Ověřuje, že Dual-Space Hybridní RAG dotaz nad `embedding_v2 halfvec(768)` využívá
HNSW index (`ix_vector_memories_hnsw_v2` / `ix_rag_memory_64d_hnsw_v2`), nikoli `Seq Scan`,
a splňuje latenci p95 < 25.0 ms.

Režimy:
  --self-test           Ověří parser a fail-closed prahy nad vestavěnými JSON plány (pure stdlib).
  --explain-json PATH   Vyhodnotí uložený výstup `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)`.
  --print-sql           Vypíše parametrizovaný EXPLAIN SQL dotaz pro PG17 operátorský běh.
  --dsn ENV_OR_URL      Spustí živý EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) přes asyncpg/psycopg (pokud je dostupné).
"""

from __future__ import annotations

import argparse
import json
import math
import pathlib
import sys
from typing import Any, Dict, List, Optional, Tuple

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from backend.routing.adaptive_semantic_router import build_dual_space_hybrid_rrf_sql  # noqa: E402

DEFAULT_P95_LATENCY_LIMIT_MS: float = 25.0
EXPECTED_HNSW_INDEX_NAMES = frozenset(
    {
        "ix_vector_memories_hnsw_v2",
        "ix_rag_memory_64d_hnsw_v2",
    }
)


def build_hnsw_explain_sql(*, use_v2_halfvec: bool = True, age_node_code: Optional[str] = "LAW") -> str:
    """Vrací připravený PostgreSQL 17 `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` dotaz."""
    rrf_sql = build_dual_space_hybrid_rrf_sql(
        use_v2_halfvec=use_v2_halfvec,
        age_node_code=age_node_code,
        rrf_k=60,
    )
    return f"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)\n{rrf_sql}"


def build_index_validity_check_sql() -> str:
    """Ověří, že HNSW i GIN indexy na `vector_memories` a `rag_memory_64d` mají `pg_index.indisvalid = true`."""
    return (
        "SELECT ns.nspname AS schema_name, tbl.relname AS table_name, idx.relname AS index_name, "
        "pi.indisvalid, pi.indisready "
        "FROM pg_index pi "
        "JOIN pg_class idx ON idx.oid = pi.indexrelid "
        "JOIN pg_class tbl ON tbl.oid = pi.indrelid "
        "JOIN pg_namespace ns ON ns.oid = tbl.relnamespace "
        "WHERE ns.nspname = 'public' "
        "AND tbl.relname IN ('vector_memories', 'rag_memory_64d') "
        "AND (idx.relname LIKE '%_hnsw_%' OR idx.relname LIKE '%_gin%') "
        "ORDER BY tbl.relname, idx.relname;"
    )


def _walk_plan_nodes(node: Dict[str, Any]) -> List[Dict[str, Any]]:
    collected = [node]
    for child in node.get("Plans") or []:
        if isinstance(child, dict):
            collected.extend(_walk_plan_nodes(child))
    return collected


def compute_p95(samples_ms: List[float]) -> float:
    if not samples_ms:
        return float("inf")
    ordered = sorted(float(x) for x in samples_ms)
    idx = min(len(ordered) - 1, max(0, math.ceil(0.95 * len(ordered)) - 1))
    return round(ordered[idx], 3)


def evaluate_explain_payloads(
    payloads: List[Any],
    *,
    p95_limit_ms: float = DEFAULT_P95_LATENCY_LIMIT_MS,
    require_hnsw_index: bool = True,
) -> Tuple[bool, Dict[str, Any]]:
    """
    Fail-closed vyhodnocení 1..N výstupů `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)`:
      - Ověří přítomnost HNSW index scanu (`ix_*_hnsw_v2`) bez `Seq Scan` nad cílovými tabulkami.
      - Ověří přítomnost metrik bufferů (`Shared Hit Blocks` / `Shared Read Blocks`).
      - Ověří p95 `Execution Time` < `p95_limit_ms` (výchozí 25.0 ms).
    """
    exec_times: List[float] = []
    hnsw_indexes_seen: set[str] = set()
    seq_scans_on_rag: List[str] = []
    has_buffers_info = False
    errors: List[str] = []

    if not payloads:
        return False, {"errors": ["Nebyl předán žádný EXPLAIN JSON payload."]}

    for idx, raw in enumerate(payloads):
        root_doc = raw[0] if isinstance(raw, list) and raw else raw
        if not isinstance(root_doc, dict) or not isinstance(root_doc.get("Plan"), dict):
            errors.append(f"Payload[{idx}] nemá platný kořenový objekt 'Plan'.")
            continue

        exec_ms = root_doc.get("Execution Time")
        if exec_ms is None or isinstance(exec_ms, bool) or not math.isfinite(float(exec_ms)):
            errors.append(f"Payload[{idx}] neobsahuje numerické 'Execution Time'.")
        else:
            exec_times.append(float(exec_ms))

        nodes = _walk_plan_nodes(root_doc["Plan"])
        for n in nodes:
            if "Shared Hit Blocks" in n or "Shared Read Blocks" in n:
                has_buffers_info = True
            node_type = str(n.get("Node Type") or "")
            rel_name = str(n.get("Relation Name") or "")
            index_name = str(n.get("Index Name") or "")
            if index_name in EXPECTED_HNSW_INDEX_NAMES or index_name.endswith("_hnsw_v2"):
                if "Index" in node_type:
                    hnsw_indexes_seen.add(index_name)
            if node_type == "Seq Scan" and rel_name in ("vector_memories", "rag_memory_64d"):
                seq_scans_on_rag.append(rel_name)

    p95_ms = compute_p95(exec_times)
    if require_hnsw_index and not hnsw_indexes_seen:
        errors.append("Plán nevyužívá HNSW index (očekáván ix_vector_memories_hnsw_v2 nebo ix_rag_memory_64d_hnsw_v2).")
    if seq_scans_on_rag:
        errors.append(f"Detekován zakázaný Seq Scan nad RAG tabulkami: {sorted(set(seq_scans_on_rag))}.")
    if not has_buffers_info:
        errors.append("Chybí statistiky BUFFERS (spusťte EXPLAIN s volbou BUFFERS).")
    if not math.isfinite(p95_ms) or p95_ms >= p95_limit_ms:
        errors.append(f"p95 latence {p95_ms} ms překračuje SLA limit < {p95_limit_ms} ms.")

    report = {
        "samples": len(exec_times),
        "p95_ms": p95_ms,
        "p95_limit_ms": p95_limit_ms,
        "hnsw_indexes_seen": sorted(hnsw_indexes_seen),
        "seq_scans_on_rag": sorted(set(seq_scans_on_rag)),
        "has_buffers_info": has_buffers_info,
        "errors": errors,
    }
    return len(errors) == 0, report


def _run_self_test() -> int:
    good_plan = [
        {
            "Plan": {
                "Node Type": "Limit",
                "Shared Hit Blocks": 42,
                "Shared Read Blocks": 0,
                "Plans": [
                    {
                        "Node Type": "Index Scan",
                        "Relation Name": "vector_memories",
                        "Index Name": "ix_vector_memories_hnsw_v2",
                        "Shared Hit Blocks": 30,
                        "Shared Read Blocks": 0,
                    },
                    {
                        "Node Type": "Bitmap Index Scan",
                        "Index Name": "ix_vector_memories_content_tsv_gin",
                        "Shared Hit Blocks": 12,
                        "Shared Read Blocks": 0,
                    },
                ],
            },
            "Execution Time": 11.4,
        }
    ]
    bad_seq_plan = [
        {
            "Plan": {
                "Node Type": "Seq Scan",
                "Relation Name": "vector_memories",
                "Shared Hit Blocks": 150,
                "Shared Read Blocks": 50,
            },
            "Execution Time": 48.9,
        }
    ]
    ok_good, rep_good = evaluate_explain_payloads([good_plan])
    ok_bad, rep_bad = evaluate_explain_payloads([bad_seq_plan])

    if not ok_good:
        print(f"FAIL: Očekávaný průchod good_plan selhal: {rep_good}", file=sys.stderr)
        return 1
    if ok_bad:
        print(f"FAIL: Očekávané selhání bad_seq_plan prošlo: {rep_bad}", file=sys.stderr)
        return 1

    validity_sql = build_index_validity_check_sql()
    if "indisvalid" not in validity_sql or "vector_memories" not in validity_sql or "rag_memory_64d" not in validity_sql:
        print("FAIL: Index validity SQL postrádá povinné kontroly.", file=sys.stderr)
        return 1

    print(
        f"PASS: HNSW EXPLAIN gate self-test OK "
        f"(good p95={rep_good['p95_ms']}ms < {DEFAULT_P95_LATENCY_LIMIT_MS}ms; "
        f"bad caught={len(rep_bad['errors'])} errors; indisvalid SQL OK)."
    )
    return 0


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Verify PG17 HNSW EXPLAIN (ANALYZE, BUFFERS) latency and index plan.")
    parser.add_argument("--self-test", action="store_true", help="Run pure-stdlib self-test against sample JSON plans.")
    parser.add_argument("--print-sql", action="store_true", help="Print EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) SQL.")
    parser.add_argument(
        "--print-validity-sql",
        action="store_true",
        help="Print pg_index.indisvalid verification SQL for vector_memories and rag_memory_64d.",
    )
    parser.add_argument("--explain-json", type=pathlib.Path, help="Path to JSON file with EXPLAIN output.")
    parser.add_argument("--p95-limit-ms", type=float, default=DEFAULT_P95_LATENCY_LIMIT_MS, help="p95 latency SLA in ms.")
    args = parser.parse_args(argv)

    if args.print_validity_sql:
        print(build_index_validity_check_sql())
        return 0
    if args.print_sql:
        print(build_hnsw_explain_sql())
        return 0
    if args.self_test:
        return _run_self_test()
    if args.explain_json:
        raw_data = json.loads(args.explain_json.read_text(encoding="utf-8"))
        payloads = raw_data if isinstance(raw_data, list) and raw_data and isinstance(raw_data[0], list) else [raw_data]
        ok, report = evaluate_explain_payloads(payloads, p95_limit_ms=args.p95_limit_ms)
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return 0 if ok else 1

    parser.print_help()
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
