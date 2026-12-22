#!/usr/bin/env python3
"""
O.M.N.I.S. APEX (v4.5.0-GA) — Continuous Reverse Error-Family Auditor.

Pure Python standard-library scanner (zero external dependencies) that audits
the repository across taxonomic families FAMILY-01 through FAMILY-06:
  - FAMILY-01: SILENT_CONTRACT_DRIFT
  - FAMILY-02: SPLIT_BRAIN_PERSISTENCE
  - FAMILY-03: FAIL_OPEN_ILLUSION
  - FAMILY-04: ZOMBIE_LEGACY_ARTIFACT
  - FAMILY-05: ENVIRONMENT_AND_MODEL_ROT
  - FAMILY-06: PERMISSION_AND_TEST_HARNESS_BLINDSPOT

Exit codes:
  0 — No P0 violations detected (P1/P2 warnings may still be listed).
  1 — One or more critical P0 violations detected (CI/CD blocking gate).
"""

from __future__ import annotations

import argparse
import ast
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Iterable, List, Optional, Sequence, Set, Tuple

SELF_NAME = "audit_error_families.py"
SKIP_DIRS: Set[str] = {
    ".git",
    ".gradle",
    "__pycache__",
    "build",
    ".venv",
    "venv",
    "node_modules",
    ".pytest_cache",
    ".ruff_cache",
    ".mypy_cache",
}
SCAN_ROOT_TARGETS: Tuple[str, ...] = (
    "backend",
    "app",
    "alembic",
    "scripts",
    "tests",
    ".github/workflows",
    "Dockerfile",
    "docker-compose.yml",
    "Caddyfile",
    ".env.example",
    "conftest.py",
    "requirements.txt",
)

SEVERITY_ORDER = {"P0": 0, "P1": 1, "P2": 2}


@dataclass(frozen=True)
class Finding:
    family: str
    severity: str
    rule_id: str
    file: str
    line: int
    message: str
    snippet: str = ""


def _rel(root: Path, path: Path) -> str:
    try:
        return path.resolve().relative_to(root.resolve()).as_posix()
    except ValueError:
        return path.as_posix()


def _read_text(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def _iter_files(root: Path) -> List[Path]:
    collected: List[Path] = []
    seen: Set[Path] = set()
    for target in SCAN_ROOT_TARGETS:
        tp = root / target
        if not tp.exists():
            continue
        if tp.is_file():
            resolved = tp.resolve()
            if resolved not in seen and tp.name != SELF_NAME:
                seen.add(resolved)
                collected.append(tp)
        elif tp.is_dir():
            for dirpath, dirnames, filenames in os.walk(tp):
                dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIRS)
                for fname in sorted(filenames):
                    if fname == SELF_NAME:
                        continue
                    fp = Path(dirpath) / fname
                    resolved = fp.resolve()
                    if resolved not in seen:
                        seen.add(resolved)
                        collected.append(fp)
    return collected


def _add(
    findings: List[Finding],
    root: Path,
    path: Path,
    line: int,
    family: str,
    severity: str,
    rule_id: str,
    message: str,
    snippet: str = "",
) -> None:
    clean_snippet = snippet.strip().replace("\r", "").replace("\n", " ")
    if len(clean_snippet) > 140:
        clean_snippet = clean_snippet[:137] + "..."
    findings.append(
        Finding(
            family=family,
            severity=severity,
            rule_id=rule_id,
            file=_rel(root, path),
            line=max(1, line),
            message=message,
            snippet=clean_snippet,
        )
    )


def _line_snippet(lines: Sequence[str], lineno: int) -> str:
    if 1 <= lineno <= len(lines):
        return lines[lineno - 1]
    return ""


def _is_test_path(rel_path: str) -> bool:
    parts = rel_path.split("/")
    name = parts[-1]
    return (
        "tests" in parts
        or "test" in parts
        or "androidTest" in parts
        or name.startswith("test_")
        or name == "conftest.py"
        or name.endswith("Test.kt")
    )


def _is_except_exception(handler: ast.ExceptHandler) -> bool:
    if handler.type is None:
        return True
    if isinstance(handler.type, ast.Name) and handler.type.id in ("Exception", "BaseException"):
        return True
    if isinstance(handler.type, ast.Tuple):
        for elt in handler.type.elts:
            if isinstance(elt, ast.Name) and elt.id in ("Exception", "BaseException"):
                return True
    return False


def _returns_trivial_or_swallows(body: Sequence[ast.stmt]) -> Optional[str]:
    if not body:
        return "empty handler"
    for stmt in body:
        if isinstance(stmt, ast.Raise):
            return None
    last = body[-1]
    if isinstance(last, ast.Pass):
        return "bare pass"
    if isinstance(last, ast.Return):
        val = last.value
        if val is None or (isinstance(val, ast.Constant) and val.value in (None, "", 0, False, True)):
            return f"returns {ast.unparse(val) if val is not None else 'None'}"
        if isinstance(val, (ast.Dict, ast.List)) and not (
            (isinstance(val, ast.Dict) and val.keys) or (isinstance(val, ast.List) and val.elts)
        ):
            return f"returns empty {type(val).__name__.lower()}"
    return None


def _scan_python_ast(
    root: Path,
    path: Path,
    rel: str,
    text: str,
    lines: List[str],
    findings: List[Finding],
) -> None:
    try:
        tree = ast.parse(text, filename=rel)
    except SyntaxError as exc:
        _add(
            findings,
            root,
            path,
            exc.lineno or 1,
            "FAMILY-01",
            "P0",
            "F01_PY_SYNTAX",
            f"Python syntax error: {exc.msg}",
            _line_snippet(lines, exc.lineno or 1),
        )
        return

    is_test = _is_test_path(rel)

    for node in ast.walk(tree):
        # FAMILY-01: Request Pydantic models missing extra="forbid"
        if not is_test and isinstance(node, ast.ClassDef) and node.name.endswith("Request"):
            bases = [ast.unparse(b) for b in node.bases]
            if any(b.endswith("BaseModel") for b in bases):
                has_extra = False
                for item in node.body:
                    if isinstance(item, ast.Assign):
                        for tgt in item.targets:
                            if isinstance(tgt, ast.Name) and tgt.id == "model_config":
                                if "forbid" in ast.unparse(item.value):
                                    has_extra = True
                if not has_extra:
                    _add(
                        findings,
                        root,
                        path,
                        node.lineno,
                        "FAMILY-01",
                        "P1",
                        "F01_MISSING_EXTRA_FORBID",
                        f"Pydantic request model '{node.name}' omits model_config=ConfigDict(extra='forbid').",
                        _line_snippet(lines, node.lineno),
                    )

        # FAMILY-01: Sync*Item.timestamp missing default
        if not is_test and isinstance(node, ast.ClassDef) and node.name.startswith("Sync") and node.name.endswith("Item"):
            for item in node.body:
                if (
                    isinstance(item, ast.AnnAssign)
                    and isinstance(item.target, ast.Name)
                    and item.target.id == "timestamp"
                    and item.value is None
                ):
                    _add(
                        findings,
                        root,
                        path,
                        item.lineno,
                        "FAMILY-01",
                        "P0",
                        "F01_SYNC_TIMESTAMP_NO_DEFAULT",
                        f"{node.name}.timestamp has no default value (HTTP 422 on omitted client timestamp).",
                        _line_snippet(lines, item.lineno),
                    )

        # FAMILY-03: Broad except Exception (BLE001) swallowing errors / returning default
        if not is_test and isinstance(node, ast.ExceptHandler) and _is_except_exception(node):
            reason = _returns_trivial_or_swallows(node.body)
            if reason is not None:
                is_critical_file = rel in {
                    "backend/sync_gateway.py",
                    "backend/app/db_engine.py",
                    "backend/routers/inference.py",
                    "backend/engine_router.py",
                }
                sev = "P0" if is_critical_file else "P1"
                _add(
                    findings,
                    root,
                    path,
                    node.lineno,
                    "FAMILY-03",
                    sev,
                    "F03_BLE001_SWALLOW",
                    f"Broad except handler swallows exception ({reason}).",
                    _line_snippet(lines, node.lineno),
                )

        # FAMILY-03: except ImportError fake BaseModel/BaseSettings shim
        if not is_test and isinstance(node, ast.ExceptHandler):
            if isinstance(node.type, ast.Name) and node.type.id == "ImportError":
                body_src = ast.unparse(node)
                if "class BaseModel" in body_src or "class BaseSettings" in body_src:
                    _add(
                        findings,
                        root,
                        path,
                        node.lineno,
                        "FAMILY-03",
                        "P2",
                        "F03_FAKE_PYDANTIC_FALLBACK",
                        "except ImportError defines a fake BaseModel/BaseSettings stub.",
                        _line_snippet(lines, node.lineno),
                    )

        # FAMILY-06: Global os.environ mutation in conftest.py / tests
        if is_test and isinstance(node, ast.Call):
            fn_src = ast.unparse(node.func)
            if fn_src in ("os.environ.setdefault", "os.environ.update", "os.environ.pop"):
                _add(
                    findings,
                    root,
                    path,
                    node.lineno,
                    "FAMILY-06",
                    "P1",
                    "F06_TEST_GLOBAL_ENV_MUTATION",
                    f"Direct {fn_src}(...) mutation in test file instead of scoped monkeypatch.setenv.",
                    _line_snippet(lines, node.lineno),
                )
        if is_test and isinstance(node, ast.Assign):
            for tgt in node.targets:
                tgt_src = ast.unparse(tgt)
                if tgt_src.startswith("os.environ["):
                    _add(
                        findings,
                        root,
                        path,
                        node.lineno,
                        "FAMILY-06",
                        "P1",
                        "F06_TEST_GLOBAL_ENV_MUTATION",
                        "Direct os.environ[...] assignment in test file without monkeypatch fixture.",
                        _line_snippet(lines, node.lineno),
                    )


def _scan_python_text(
    root: Path,
    path: Path,
    rel: str,
    text: str,
    lines: List[str],
    findings: List[Finding],
) -> None:
    is_test = _is_test_path(rel)

    # FAMILY-01: Flattened APIRoute stripping dependency_overrides_provider
    if rel == "backend/main.py" and "original_router.routes" in text:
        for idx, line in enumerate(lines, start=1):
            if "original_router.routes" in line:
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-01",
                    "P0",
                    "F01_ROUTE_FLATTEN_OVERRIDES",
                    "Flattening route.original_router.routes may drop dependency_overrides_provider=app.",
                    line,
                )

    # FAMILY-01: Obsolete gemma4_local in cascade mode Literal (cloud-only architecture)
    for idx, line in enumerate(lines, start=1):
        if not is_test and re.search(r'Literal\[[^\]]*"gemma4_local"[^\]]*\]', line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_OBSOLETE_GEMMA4_LOCAL_MODE",
                "Cascade mode Literal still includes removed local provider 'gemma4_local'.",
                line,
            )
        if not is_test and re.search(r"payload\.messages\s+or\s+payload\.records", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_SYNC_DROP_RECORDS",
                "Short-circuit 'payload.messages or payload.records' silently drops records if both are provided.",
                line,
            )
        if not is_test and "SHANNON_ENTROPY_BIFURCATION_LIMIT" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_ENTROPY_SEMANTIC_DRIFT",
                "2.08 is named BIFURCATION_LIMIT while csr_graph defines it as upper numerical sanity cap (> ln(8)).",
                line,
            )
        if not is_test and re.search(r"S\s*<\s*2[.,]08\s*překročen", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_ENTROPY_SEMANTIC_DRIFT",
                "Refusal text reports 'S < 2.08 překročen' contradicting sanity-cap semantics.",
                line,
            )

    # FAMILY-02: URL normalizer gaps & CHAR(64) hash drift
    if rel in ("alembic/env.py", "backend/database.py"):
        if "sqlite+aiosqlite" not in text:
            _add(
                findings,
                root,
                path,
                1,
                "FAMILY-02",
                "P0",
                "F02_URL_MISSING_AIOSQLITE",
                "Async DB URL normalizer does not convert sqlite:/// -> sqlite+aiosqlite:///.",
                _line_snippet(lines, 1),
            )
        if "postgresql+psycopg://" not in text:
            _add(
                findings,
                root,
                path,
                1,
                "FAMILY-02",
                "P0",
                "F02_URL_MISSING_PSYCOPG",
                "Async DB URL normalizer does not explicitly handle postgresql+psycopg://.",
                _line_snippet(lines, 1),
            )
    if rel.startswith("alembic/versions/"):
        for idx, line in enumerate(lines, start=1):
            if re.search(r"sa\.CHAR\(\s*length\s*=\s*64\s*\)", line):
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-02",
                    "P2",
                    "F02_CHAR64_HASH_DRIFT",
                    "CHAR(64) used for hex hash (risk of blank padding drift vs VARCHAR(64)).",
                    line,
                )

    # FAMILY-03: Gatekeeper G5/G6 swallowed, mock_audit_hash, retry_after clamp, fake 200 error
    for idx, line in enumerate(lines, start=1):
        if not is_test and re.search(r'gate_id\s+in\s*\(\s*"G1"\s*,\s*"G2"\s*,\s*"G3"\s*,\s*"G4"\s*\)', line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P0",
                "F03_GATEKEEPER_G5_G6_SWALLOW",
                "Only G1-G4 GatekeeperChainExceptions re-raised; G5/G6 failures may be swallowed and committed.",
                line,
            )
        if not is_test and "mock_audit_hash" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P0",
                "F03_MOCK_AUDIT_HASH",
                "Mock audit hash returned instead of fail-closed error in production.",
                line,
            )
        if not is_test and re.search(r'audit_status\s*=\s*"DEGRADED"', line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P0",
                "F03_DEGRADED_AUDIT_HTTP200",
                "ZK audit ledger write failure degrades silently under HTTP 200.",
                line,
            )
        if not is_test and re.search(r"min\(\s*300\.0\s*,", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_RETRY_AFTER_CLAMP_300",
                "Retry-After clamped to 300s, truncating daily UTC-midnight quota cooldowns.",
                line,
            )
        if not is_test and re.search(r'return\s+\{\s*"status"\s*:\s*"error"', line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_HTTP200_ERROR_BODY",
                "Endpoint returns {'status': 'error', ...} dict instead of raising HTTPException.",
                line,
            )
        if not is_test and re.search(r"except\s+Exception\s*:\s*body\s*=\s*\{\}", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P0",
                "F03_SYNC_PAYLOAD_SWALLOW",
                "Invalid sync payload_json silently replaced with empty dict and acknowledged.",
                line,
            )

    # FAMILY-04: Legacy shims & Firestore aliases
    if rel in ("backend/app/main.py", "backend/sync_router.py", "backend/dev_router.py"):
        _add(
            findings,
            root,
            path,
            1,
            "FAMILY-04",
            "P1",
            "F04_COMPAT_SHIM",
            "Legacy compatibility shim module still present; verify zero callers and retire.",
            _line_snippet(lines, 1),
        )
    if rel == "backend/security/in_memory_store.py":
        for idx, line in enumerate(lines, start=1):
            if re.match(r"fs_[a-z_]+\s*=", line):
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-04",
                    "P1",
                    "F04_FIRESTORE_ALIAS",
                    "Legacy Firestore-style fs_* alias still exported.",
                    line,
                )

    # FAMILY-05: Hardcoded models, stale pricing, top_k, gemma4 num_ctx
    model_pat = re.compile(r'"(gemini-(?:3\.5-flash|3\.1-pro-preview|2\.5-flash|flash-latest)|gemma4-[^"]*)"')
    for idx, line in enumerate(lines, start=1):
        if not is_test:
            m = model_pat.search(line)
            if m:
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-05",
                    "P1",
                    "F05_HARDCODED_MODEL_ID",
                    f"Hardcoded model ID '{m.group(1)}' outside dynamic registry.",
                    line,
                )
            if re.search(r'"top_k"\s*:', line):
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-05",
                    "P1",
                    "F05_LEGACY_TOP_K",
                    "Legacy sampling parameter 'top_k' detected.",
                    line,
                )
            if "gemma4:e4b" in line and "DISALLOWED_LEGACY_MODEL_IDS" not in line:
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-05",
                    "P1",
                    "F05_REMOVED_LOCAL_MODEL",
                    "Removed local model 'gemma4:e4b' referenced outside DISALLOWED_LEGACY_MODEL_IDS.",
                    line,
                )
            if re.search(r"(?:0\.35|1\.05|0\.0005)\b", line) and (
                "price" in line.lower() or "cost" in line.lower() or "rate" in line.lower()
            ):
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-05",
                    "P1",
                    "F05_HARDCODED_MODEL_PRICING",
                    "Hardcoded stale token pricing constant detected.",
                    line,
                )

    # FAMILY-06: Reserved .local email in tests / prod mutation leaks
    if is_test:
        for idx, line in enumerate(lines, start=1):
            if re.search(r"@omnis\.local\b", line):
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-06",
                    "P1",
                    "F06_RESERVED_LOCAL_EMAIL",
                    "Reserved .local email domain is rejected by Pydantic EmailStr.",
                    line,
                )
            if re.search(r"db_module\.(?:engine|async_session_factory)\s*=", line):
                if "monkeypatch" not in line and "finally:" not in text:
                    _add(
                        findings,
                        root,
                        path,
                        idx,
                        "FAMILY-06",
                        "P1",
                        "F06_TEST_UNRESTORED_GLOBAL",
                        "Module-level DB global mutated in test without monkeypatch/finally restore.",
                        line,
                    )
            if "@app.get(\"/_test_" in line or "@app.post(\"/_test_" in line:
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-06",
                    "P1",
                    "F06_TEST_MUTATES_APP_ROUTES",
                    "Test permanently registers a route on the global FastAPI app.",
                    line,
                )
        if rel == "tests/test_prod_db_failfast.py":
            for idx, line in enumerate(lines, start=1):
                if re.search(r"db_module\.(?:engine|async_session_factory)\s*=", line) and "monkeypatch" not in line:
                    _add(
                        findings,
                        root,
                        path,
                        idx,
                        "FAMILY-06",
                        "P1",
                        "F06_TEST_UNRESTORED_GLOBAL",
                        "Mutates db_module global without restoring original value in teardown.",
                        line,
                    )


def _scan_kotlin(
    root: Path,
    path: Path,
    rel: str,
    text: str,
    lines: List[str],
    findings: List[Finding],
) -> None:
    is_test = _is_test_path(rel)

    for idx, line in enumerate(lines, start=1):
        # FAMILY-01
        if not is_test and "?user_input=" in line and "put(\"user_input\"" in text:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_DUAL_QUERY_BODY_INPUT",
                "Sends 'user_input' both as URL query parameter and in JSON body.",
                line,
            )
        if not is_test and "mostSignificantBits and Long.MAX_VALUE" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_LOSSY_UUID_TO_LONG",
                "Lossy UUID -> Long conversion risks PK collision and breaks round-trip identity.",
                line,
            )
        if not is_test and "ecoMode: Boolean = false" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-01",
                "P1",
                "F01_SPLIT_ECO_DEFAULT",
                "Default ecoMode=false conflicts with OmnisGeminiClient._isEcoModeEnabled=true.",
                line,
            )

        # FAMILY-02
        if "fallbackToDestructiveMigration" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-02",
                "P0",
                "F02_DESTRUCTIVE_ROOM_MIGRATION",
                "fallbackToDestructiveMigration() violates zero-data-loss invariant.",
                line,
            )
        if not is_test and "omnis_local_db" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-02",
                "P1",
                "F02_LEGACY_LOCAL_DB_NAME",
                "Legacy 'omnis_local_db' name referenced (SSOT is 'omnis_encrypted_db').",
                line,
            )
        if not is_test and "DATABASE_URL" in line and "postgresql+asyncpg://" in text and "postgresql+psycopg://" not in text:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-02",
                "P1",
                "F02_KT_URL_MISSING_PSYCOPG",
                "Kotlin DB URL parser handles postgresql+asyncpg:// but omits postgresql+psycopg://.",
                line,
            )

        # FAMILY-03
        if not is_test and re.search(r'defenseTier(?:\s*:\s*String)?\s*=\s*"APPROVED"', line):
            sev = "P0" if "OmnisGeminiClient.kt" in rel and "val defenseTier" not in line else "P1"
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                sev,
                "F03_DEFAULT_APPROVED_TIER",
                "Hardcoded defenseTier=\"APPROVED\" fails open without gate/confidence verification.",
                line,
            )
        if not is_test and re.search(r"\.coerceIn\(", line) and (
            "retry" in line.lower() or "confidence" in line.lower() or "remaining" in line.lower()
        ):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_COERCE_IN_TELEMETRY",
                "coerceIn(...) clips server telemetry, Retry-After, or confidence score.",
                line,
            )
        if not is_test and ("OFFLINE_SIMULATION" in line or "executeOfflineSimulation" in line or "isSimulated: Boolean = true" in line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_OFFLINE_SIM_SYMBOL",
                "Offline AI simulation symbol/mode remains in gateway/circuit-breaker contract.",
                line,
            )
        if not is_test and "deleteOrphanedDatabaseFiles(" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P0",
                "F03_DELETE_ORPHANED_DB",
                "KeyStore error path deletes database files and risks irreversible user data loss.",
                line,
            )
        if not is_test and "klíč držen pouze v paměti" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P0",
                "F03_EPHEMERAL_RAM_DB_KEY",
                "SQLCipher key kept only in RAM after KeyStore failure causes data loss on restart.",
                line,
            )
        if not is_test and "private var isCircuitBreakerOpen = false" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_SPLIT_CIRCUIT_FLAG",
                "Duplicate local isCircuitBreakerOpen flag diverges from OmnisCircuitBreaker SSOT.",
                line,
            )
        if not is_test and "isProceedAllowed = true" in line and "CircuitState.OPEN" in text:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_OPEN_CIRCUIT_ALLOW_FLAG",
                "AkgeInterceptor returns isProceedAllowed=true while circuit breaker is OPEN.",
                line,
            )

        # FAMILY-04
        if not is_test and re.search(r"^\s*import\s+java\.sql\.", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-04",
                "P1",
                "F04_ANDROID_JAVA_SQL",
                "Direct java.sql JDBC import inside Android application source.",
                line,
            )
        if not is_test and re.search(r"^\s*import\s+com\.google\.firebase\.", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-04",
                "P1",
                "F04_LEGACY_FIREBASE_IMPORT",
                "Legacy Firebase import detected in sovereign non-GCP client.",
                line,
            )

        # FAMILY-05
        if not is_test:
            m = re.search(r'"(gemini-(?:3\.5-flash|3\.1-pro-preview|2\.5-flash|flash-latest)|gemma4-[^"]*)"', line)
            if m:
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-05",
                    "P1",
                    "F05_HARDCODED_MODEL_ID",
                    f"Hardcoded model ID '{m.group(1)}' in Android client.",
                    line,
                )

        # FAMILY-06: Compose touch targets < 48.dp
        if not is_test:
            m_dp = re.search(r"\.(?:size|height|width)\(\s*(\d+)\.dp\s*\)", line)
            if m_dp and int(m_dp.group(1)) < 48:
                context_window = "\n".join(lines[max(0, idx - 6): min(len(lines), idx + 3)])
                if any(tok in context_window for tok in ("IconButton", ".clickable", "Button(", "FilterChip", "AssistChip")):
                    _add(
                        findings,
                        root,
                        path,
                        idx,
                        "FAMILY-06",
                        "P2",
                        "F06_TOUCH_TARGET_UNDER_48DP",
                        f"Interactive Compose element may have touch target {m_dp.group(1)}.dp < 48.dp.",
                        line,
                    )
            if "android.hardware.biometrics.BiometricPrompt" in line:
                _add(
                    findings,
                    root,
                    path,
                    idx,
                    "FAMILY-06",
                    "P1",
                    "F06_RAW_BIOMETRIC_API28",
                    "Raw platform BiometricPrompt requires API 28+; prefer androidx.biometric compat.",
                    line,
                )

    # Check OmnisDatabase.kt for missing legacy omnis_local_db migration & ignored outcome
    if rel.endswith("OmnisDatabase.kt"):
        if "omnis_encrypted_db" in text and "omnis_local_db" not in text:
            _add(
                findings,
                root,
                path,
                33,
                "FAMILY-02",
                "P0",
                "F02_MISSING_LOCAL_TO_ENCRYPTED_MIGRATION",
                "OmnisDatabase uses 'omnis_encrypted_db' without one-time migration from legacy 'omnis_local_db'.",
                _line_snippet(lines, 33),
            )
        if "migratePlaintextToSqlCipherIfNeeded(" in text and "FAILED_FALLBACK" not in text:
            for idx, line in enumerate(lines, start=1):
                if "migratePlaintextToSqlCipherIfNeeded(" in line:
                    _add(
                        findings,
                        root,
                        path,
                        idx,
                        "FAMILY-03",
                        "P0",
                        "F03_IGNORED_CIPHER_MIGRATION_RESULT",
                        "Return value of migratePlaintextToSqlCipherIfNeeded() is ignored (FAILED_FALLBACK unchecked).",
                        line,
                    )

    # Check OmnisViewModel.logout() resets
    if rel.endswith("OmnisViewModel.kt") and "fun logout()" in text:
        m = re.search(r"fun logout\(\)\s*\{([^}]*)\}", text)
        if m:
            logout_body = m.group(1)
            start_line = text[: m.start()].count("\n") + 1
            for field in ("modifySystemState", "inputQuery", "isCircuitBreakerTripped", "pendingOpenServerVault"):
                if field not in logout_body:
                    _add(
                        findings,
                        root,
                        path,
                        start_line,
                        "FAMILY-03",
                        "P1",
                        "F03_LOGOUT_STATE_LEAK",
                        f"OmnisViewModel.logout() does not reset '{field}'.",
                        _line_snippet(lines, start_line),
                    )


def _scan_sql(
    root: Path,
    path: Path,
    rel: str,
    text: str,
    lines: List[str],
    findings: List[Finding],
) -> None:
    for idx, line in enumerate(lines, start=1):
        stripped = line.strip().upper()
        if stripped in ("BEGIN;", "COMMIT;"):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-02",
                "P0",
                "F02_SQL_EXPLICIT_TX",
                f"Explicit '{stripped}' inside SQL init script is unsafe for transactional runners.",
                line,
            )
        if re.search(r"GRANT\s+ALL\s+ON\s+ALL\s+TABLES\s+IN\s+SCHEMA\s+public\s+TO\s+omnis_sync_repl", line, re.IGNORECASE):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-02",
                "P0",
                "F02_REPL_OVERPRIVILEGED_GRANT",
                "omnis_sync_repl receives GRANT ALL on all public tables (exposes zk_audit_ledger & secret_vault).",
                line,
            )


def _scan_shell(
    root: Path,
    path: Path,
    rel: str,
    lines: List[str],
    findings: List[Finding],
) -> None:
    for idx, line in enumerate(lines, start=1):
        if rel == "backend/db/entrypoint.sh" and "|| echo" in line:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-03",
                "P1",
                "F03_SHELL_SWALLOW_EXIT_CODE",
                "entrypoint.sh uses '|| echo', masking non-zero SQL/bootstrap exit codes.",
                line,
            )


def _scan_proguard(
    root: Path,
    path: Path,
    lines: List[str],
    findings: List[Finding],
) -> None:
    for idx, line in enumerate(lines, start=1):
        if re.search(r"^\s*-keep\s+class\s+(?:com\.example|com\.omnis\.apex)\..*\*\*\s*\{\s*\*\s*;\s*\}", line):
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-04",
                "P2",
                "F04_BROAD_PROGUARD_KEEP",
                "Overly broad wildcard -keep rule defeats R8 shrinking.",
                line,
            )


def _scan_requirements(
    root: Path,
    path: Path,
    lines: List[str],
    findings: List[Finding],
) -> None:
    for idx, line in enumerate(lines, start=1):
        s = line.strip()
        if not s or s.startswith("#") or s.startswith("-"):
            continue
        if ">=" in s and "<" not in s and "==" not in s:
            _add(
                findings,
                root,
                path,
                idx,
                "FAMILY-05",
                "P2",
                "F05_UNPINNED_REQUIREMENT",
                f"Dependency '{s}' uses lower bound '>=' with no upper bound or exact pin.",
                line,
            )


def _scan_backup_xml(
    root: Path,
    path: Path,
    text: str,
    findings: List[Finding],
) -> None:
    required_excludes = (
        "omnis_encrypted_db",
        "omnis_local_db",
        "omnis_secure_prefs.xml",
        "omnis_keystore_cipher_prefs.xml",
    )
    for req in required_excludes:
        if req not in text:
            _add(
                findings,
                root,
                path,
                1,
                "FAMILY-06",
                "P0",
                "F06_BACKUP_MISSING_EXCLUDE",
                f"Backup/extraction rules do not exclude sensitive store '{req}'.",
                "",
            )


def _scan_infra_cross_checks(root: Path, findings: List[Finding]) -> None:
    # 1. Duplicate init*.sql scripts (FAMILY-02)
    init_sql = root / "backend/db/init.sql"
    init_alt = root / "backend/db/init-omnis-db.sql"
    if init_sql.exists() and init_alt.exists():
        _add(
            findings,
            root,
            init_alt,
            1,
            "FAMILY-02",
            "P0",
            "F02_DUPLICATE_INIT_SQL",
            "Diverging init-omnis-db.sql coexists with backend/db/init.sql (split-brain DB bootstrap).",
            "",
        )

    # 2. ElectricSQL max_slot_wal_keep_size check (FAMILY-02)
    compose = root / "docker-compose.yml"
    if compose.exists():
        ctext = _read_text(compose)
        if "max_slot_wal_keep_size" not in ctext:
            _add(
                findings,
                root,
                compose,
                1,
                "FAMILY-02",
                "P0",
                "F02_MISSING_WAL_KEEP_SIZE",
                "docker-compose.yml does not configure max_slot_wal_keep_size for ElectricSQL 1.8.1.",
                "",
            )

    # 3. Port parity across Dockerfile, docker-compose.yml, Caddyfile, deploy.yml (FAMILY-05)
    dockerfile = root / "Dockerfile"
    caddy = root / "Caddyfile"
    deploy_yml = root / ".github/workflows/deploy.yml"
    ports_found: List[Tuple[Path, str]] = []
    for p in (dockerfile, compose, caddy, deploy_yml):
        if not p.exists():
            continue
        t = _read_text(p)
        if re.search(r"\b8080\b", t):
            ports_found.append((p, "8080"))
        if re.search(r"\b8000\b", t):
            ports_found.append((p, "8000"))
    unique_ports = {pt for _, pt in ports_found}
    if "8080" in unique_ports and "8000" in unique_ports:
        for p, pt in ports_found:
            if pt == "8080":
                _add(
                    findings,
                    root,
                    p,
                    1,
                    "FAMILY-05",
                    "P0",
                    "F05_PORT_MISMATCH_8080_8000",
                    f"{_rel(root, p)} binds/exposes port 8080 while compose/Caddy/deploy target port 8000.",
                    "",
                )

    # 4. Duplicate/conflicting security headers Caddyfile vs backend/main.py (FAMILY-05)
    main_py = root / "backend/main.py"
    if caddy.exists() and main_py.exists():
        c_txt = _read_text(caddy)
        m_txt = _read_text(main_py)
        for hdr in ("Strict-Transport-Security", "X-Frame-Options", "Referrer-Policy", "Content-Security-Policy"):
            if hdr in c_txt and hdr in m_txt:
                _add(
                    findings,
                    root,
                    main_py,
                    1,
                    "FAMILY-05",
                    "P1",
                    "F05_DUPLICATE_SECURITY_HEADER",
                    f"HTTP header '{hdr}' is set in both Caddyfile and backend/main.py (risk of duplicate/conflicting values).",
                    "",
                )

    # 5. Dangerous Android permissions vs runtime request checks (FAMILY-06)
    manifest = root / "app/src/main/AndroidManifest.xml"
    if manifest.exists():
        try:
            tree = ET.parse(manifest)
            perms: Set[str] = set()
            ns = "{http://schemas.android.com/apk/res/android}name"
            for elem in tree.getroot().findall("uses-permission"):
                name = elem.attrib.get(ns)
                if name:
                    perms.add(name)
            kt_combined = ""
            java_root = root / "app/src/main/java"
            if java_root.exists():
                for kt in java_root.rglob("*.kt"):
                    kt_combined += _read_text(kt) + "\n"
            for perm, short in (
                ("android.permission.CAMERA", "Manifest.permission.CAMERA"),
                ("android.permission.POST_NOTIFICATIONS", "Manifest.permission.POST_NOTIFICATIONS"),
                ("android.permission.RECORD_AUDIO", "Manifest.permission.RECORD_AUDIO"),
            ):
                if perm in perms and short not in kt_combined and perm not in kt_combined:
                    _add(
                        findings,
                        root,
                        manifest,
                        1,
                        "FAMILY-06",
                        "P1",
                        "F06_MISSING_RUNTIME_PERMISSION_FLOW",
                        f"Dangerous permission '{perm}' declared in AndroidManifest.xml without runtime request code.",
                        "",
                    )
        except ET.ParseError as exc:
            _add(
                findings,
                root,
                manifest,
                1,
                "FAMILY-06",
                "P0",
                "F06_MANIFEST_PARSE_ERROR",
                f"Failed to parse AndroidManifest.xml: {exc}",
                "",
            )

    # 6. deploy.yml missing flock concurrency lock (FAMILY-06)
    if deploy_yml.exists():
        d_txt = _read_text(deploy_yml)
        if "docker compose up" in d_txt and "flock" not in d_txt:
            _add(
                findings,
                root,
                deploy_yml,
                1,
                "FAMILY-06",
                "P2",
                "F06_DEPLOY_MISSING_FLOCK",
                "deploy.yml runs 'docker compose up' without a flock concurrency guard.",
                "",
            )


def run_audit(root: Path) -> List[Finding]:
    findings: List[Finding] = []
    files = _iter_files(root)

    for path in files:
        rel = _rel(root, path)
        suffix = path.suffix.lower()
        name = path.name
        text = _read_text(path)
        lines = text.splitlines()

        if suffix == ".py":
            _scan_python_ast(root, path, rel, text, lines, findings)
            _scan_python_text(root, path, rel, text, lines, findings)
        elif suffix == ".kt":
            _scan_kotlin(root, path, rel, text, lines, findings)
        elif suffix == ".sql":
            _scan_sql(root, path, rel, text, lines, findings)
        elif suffix == ".sh":
            _scan_shell(root, path, rel, lines, findings)
        elif name == "proguard-rules.pro":
            _scan_proguard(root, path, lines, findings)
        elif name.startswith("requirements") and suffix == ".txt":
            _scan_requirements(root, path, lines, findings)
        elif name in ("backup_rules.xml", "data_extraction_rules.xml"):
            _scan_backup_xml(root, path, text, findings)

    _scan_infra_cross_checks(root, findings)

    # Deduplicate exact hits
    uniq: dict[Tuple[str, str, str, int, str], Finding] = {}
    for f in findings:
        uniq[(f.family, f.severity, f.file, f.line, f.rule_id)] = f
    return sorted(
        uniq.values(),
        key=lambda f: (SEVERITY_ORDER.get(f.severity, 9), f.family, f.file, f.line, f.rule_id),
    )


def _print_text_report(findings: Sequence[Finding]) -> None:
    counts = {"P0": 0, "P1": 0, "P2": 0}
    family_counts: dict[str, int] = {}
    for f in findings:
        counts[f.severity] = counts.get(f.severity, 0) + 1
        family_counts[f.family] = family_counts.get(f.family, 0) + 1

    print("=" * 88)
    print("OMNIS_00 (v4.5.0-GA) — REVERSE ERROR-FAMILY AUDIT REPORT (FAMILY-01 .. FAMILY-06)")
    print("=" * 88)
    print(
        f"Summary: total={len(findings)} | P0={counts['P0']} | P1={counts['P1']} | P2={counts['P2']}"
    )
    if family_counts:
        fam_str = " | ".join(f"{k}={v}" for k, v in sorted(family_counts.items()))
        print(f"Families: {fam_str}")
    print("-" * 88)
    for f in findings:
        print(f"[{f.severity}] [{f.family}] {f.rule_id} :: {f.file}:{f.line}")
        print(f"       {f.message}")
        if f.snippet:
            print(f"       > {f.snippet}")
    print("-" * 88)
    if counts["P0"] > 0:
        print(f"GATE RESULT: FAIL ({counts['P0']} P0 violations found)")
    else:
        print("GATE RESULT: PASS (0 P0 violations)")


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="OMNIS continuous reverse auditor for error families FAMILY-01..FAMILY-06."
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[1],
        help="Repository root directory (defaults to parent of scripts/).",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Emit findings as structured JSON.",
    )
    args = parser.parse_args(argv)

    root = args.root.resolve()
    if not root.is_dir():
        print(f"ERROR: Root directory does not exist: {root}", file=sys.stderr)
        return 2

    findings = run_audit(root)
    p0_count = sum(1 for f in findings if f.severity == "P0")

    if args.json:
        payload = {
            "project": "OMNIS_00",
            "version": "4.5.0-GA",
            "p0_count": p0_count,
            "p1_count": sum(1 for f in findings if f.severity == "P1"),
            "p2_count": sum(1 for f in findings if f.severity == "P2"),
            "total": len(findings),
            "findings": [asdict(f) for f in findings],
        }
        print(json.dumps(payload, indent=2, ensure_ascii=False))
    else:
        _print_text_report(findings)

    return 1 if p0_count > 0 else 0


if __name__ == "__main__":
    sys.exit(main())
