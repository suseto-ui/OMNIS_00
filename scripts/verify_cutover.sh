#!/usr/bin/env bash
# ==============================================================================
# O.M.N.I.S. APEX v4.6.0-GA - Cutover & Architecture Verification Script
# Ověřuje SSOT manifest, zdraví PostgreSQL 17, Apache AGE grafu, zk_audit_ledger řetězce a Sync API.
# ==============================================================================

set -euo pipefail

BACKEND_URL="${OMNIS_BACKEND_URL:-http://localhost:8000}"
echo "=============================================================================="
echo "O.M.N.I.S. APEX v4.6.0-GA - Cutover Verification Pipeline"
echo "Target Backend URL: ${BACKEND_URL}"
echo "=============================================================================="

echo "[1/6] Ověření SSOT manifestu a parity kontraktů..."
python3 scripts/verify_ssot_manifest.py

echo "[2/6] Testování Liveness (/livez) a Readiness (/readyz) sond..."
LIVE_JSON="$(curl -sSf "${BACKEND_URL}/livez")"
READY_JSON="$(curl -sSf "${BACKEND_URL}/readyz")"
echo "Livez: ${LIVE_JSON} | Readyz: ${READY_JSON}"

echo "[3/6] Testování dostupnosti backendu a DB connection poolu..."
HEALTH_JSON="$(curl -sSf "${BACKEND_URL}/api/v1/health")"
echo "Health Response: ${HEALTH_JSON}"

echo "[4/6] Testování ElectricSQL synchronizačního endpointu..."
SYNC_PING="$(curl -sSf "${BACKEND_URL}/sync/health/ping")"
echo "Sync Gateway Ping: ${SYNC_PING}"

echo "[5/6] Ověření kognitivní inference a Apache AGE G3 brány..."
if [ -z "${OMNIS_SYNC_API_KEY:-}" ]; then
  echo "ERROR: Proměnná prostředí OMNIS_SYNC_API_KEY musí být nastavena pro cutover inference test." >&2
  exit 1
fi

INFERENCE_PAYLOAD='{
  "query": "Ověření transdisciplinární invariance 8D tenzoru po cutoveru na OSS PostgreSQL 17",
  "domain_scores": {"SYS": 0.90, "SEC": 0.92, "LAW": 0.88, "ECON": 0.85, "PSYCH": 0.80, "ECO": 0.75, "PHYS": 0.82, "SOC": 0.80},
  "priority_profile": "Balanced Core",
  "latency_ms": 14
}'

INFERENCE_RESP="$(curl -sSf -X POST "${BACKEND_URL}/api/v1/inference/analyze" \
  -H "Content-Type: application/json" \
  -H "X-OMNIS-API-KEY: ${OMNIS_SYNC_API_KEY}" \
  -d "${INFERENCE_PAYLOAD}")"

INFERENCE_STATUS="$(python3 -c 'import json, sys; data = json.loads(sys.argv[1]); print(data.get("status", ""))' "${INFERENCE_RESP}")"
if [ -z "${INFERENCE_STATUS}" ] || [ "${INFERENCE_STATUS}" = "error" ]; then
  echo "ERROR: Neočekávaný stav inference odpovědi: ${INFERENCE_STATUS:-MISSING}" >&2
  exit 1
fi

echo "Inference Response Status: ${INFERENCE_STATUS}"
echo "[6/6] Fail-closed kontrola platnosti HNSW a GIN indexů (pg_index.indisvalid = true) přes psql..."
if ! command -v psql >/dev/null 2>&1; then
  echo "ERROR: psql není nainstalováno; nelze ověřit pg_index.indisvalid na živé PG17 databázi." >&2
  exit 1
fi
if [ -z "${DATABASE_URL:-}" ]; then
  echo "ERROR: Proměnná DATABASE_URL musí být nastavena pro fail-closed ověření HNSW/GIN indexů." >&2
  exit 1
fi
PSQL_URL="${DATABASE_URL/postgresql+asyncpg:\/\//postgresql:\/\/}"
VALIDITY_SQL="$(python3 scripts/verify_hnsw_explain.py --print-validity-sql)"
INVALID_ROWS="$(psql "${PSQL_URL}" -v ON_ERROR_STOP=1 -tAc "WITH idx_check AS (${VALIDITY_SQL%;}) SELECT index_name FROM idx_check WHERE NOT indisvalid OR NOT indisready;")"
if [ -n "${INVALID_ROWS}" ]; then
  echo "ERROR: Nalezeny neplatné (INVALID/not ready) indexy: ${INVALID_ROWS}" >&2
  exit 1
fi
echo "OK: Všechny HNSW/GIN indexy mají indisvalid=true a indisready=true."
echo "POZNÁMKA (plán sjednocení tabulek): rag_memory_64d (init.sql) a vector_memories (Alembic 0001) nesou dual-space 0007 sloupce; sjednocení na jedinou tabulku proběhne až v samostatné expand-and-contract migraci po ověření PG17 produkčních dat."
echo "Všechny cutover testy proběhly úspěšně. O.M.N.I.S. APEX v4.6.0-GA je připraven pro produkční OSS provoz."
