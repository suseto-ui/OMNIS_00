#!/usr/bin/env bash
# ==============================================================================
# O.M.N.I.S. APEX v4.5.0-GA - Disaster Recovery Backup Verification Script
# Nedestruktivni overeni zalohy PostgreSQL 17 (custom dump i .sql.gz).
# V rezimu --test-restore spusti docasny izolovany PG17 kontejner, obnovi
# zalohu, overi tabulky, alembic current, secret_vault desifrovani (bez vypisu
# klicu) a hash integritu public.zk_audit_ledger. Docasny kontejner vzdy uklidi.
# ==============================================================================
set -euo pipefail

BACKUP_FILE=""
TEST_RESTORE=false
PG_IMAGE="${OMNIS_PG_IMAGE:-postgres:17-alpine}"
TMP_CONTAINER="omnis_dr_verify_$$"
TMP_PW=""

usage() {
    cat <<'EOF'
Usage: scripts/dr_verify_backup.sh <backup_file> [--test-restore]

Options:
  --test-restore   Restore backup into an isolated ephemeral PG17 container and run checks.
  --help           Show this help message.
EOF
}

for arg in "$@"; do
    case "$arg" in
        --test-restore)
            TEST_RESTORE=true
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        --*)
            echo "ERROR: Unknown option: $arg" >&2
            usage >&2
            exit 2
            ;;
        *)
            if [[ -z "$BACKUP_FILE" ]]; then
                BACKUP_FILE="$arg"
            else
                echo "ERROR: Unexpected extra argument: $arg" >&2
                exit 2
            fi
            ;;
    esac
done

cleanup() {
    if [[ "$TEST_RESTORE" == "true" ]] && command -v docker >/dev/null 2>&1; then
        docker rm -f "$TMP_CONTAINER" >/dev/null 2>&1 || true
    fi
}
trap cleanup EXIT

if [[ -z "$BACKUP_FILE" ]]; then
    echo "ERROR: Backup file path is required." >&2
    usage >&2
    exit 2
fi

if [[ ! -f "$BACKUP_FILE" || ! -r "$BACKUP_FILE" ]]; then
    echo "ERROR: Backup file does not exist or is not readable: $BACKUP_FILE" >&2
    exit 1
fi

BACKUP_SIZE="$(wc -c < "$BACKUP_FILE" | tr -d ' ')"
if [[ "$BACKUP_SIZE" -eq 0 ]]; then
    echo "ERROR: Backup file is empty (0 bytes): $BACKUP_FILE" >&2
    exit 1
fi

echo "[DR] Verifying backup file: $BACKUP_FILE (${BACKUP_SIZE} bytes)"

BACKUP_FORMAT="unknown"
case "$BACKUP_FILE" in
    *.dump|*.backup|*.pgc)
        BACKUP_FORMAT="custom"
        if ! command -v pg_restore >/dev/null 2>&1; then
            echo "UNVERIFIED_ENV: pg_restore is not installed in this environment."
            echo "Manual command: pg_restore --list \"$BACKUP_FILE\" | head -n 40"
            exit 0
        fi
        TOC_LINES="$(pg_restore --list "$BACKUP_FILE" | wc -l | tr -d ' ')"
        echo "PASS: Custom pg_dump archive readable (${TOC_LINES} TOC entries)."
        ;;
    *.sql.gz|*.gz)
        BACKUP_FORMAT="sql_gz"
        if ! gzip -t "$BACKUP_FILE"; then
            echo "ERROR: gzip integrity check failed for $BACKUP_FILE" >&2
            exit 1
        fi
        if ! gzip -dc "$BACKUP_FILE" | head -n 40 | grep -qiE "PostgreSQL database dump|CREATE TABLE|SET "; then
            echo "ERROR: Decompressed gzip file does not look like a PostgreSQL SQL dump." >&2
            exit 1
        fi
        echo "PASS: Gzipped SQL dump passed gzip -t and PostgreSQL header check."
        ;;
    *.sql)
        BACKUP_FORMAT="sql"
        if ! head -n 40 "$BACKUP_FILE" | grep -qiE "PostgreSQL database dump|CREATE TABLE|SET "; then
            echo "ERROR: File does not look like a PostgreSQL SQL dump." >&2
            exit 1
        fi
        echo "PASS: Plain SQL dump header verified."
        ;;
    *)
        if command -v pg_restore >/dev/null 2>&1 && pg_restore --list "$BACKUP_FILE" >/dev/null 2>&1; then
            BACKUP_FORMAT="custom"
            TOC_LINES="$(pg_restore --list "$BACKUP_FILE" | wc -l | tr -d ' ')"
            echo "PASS: Detected custom pg_dump format (${TOC_LINES} TOC entries)."
        else
            echo "ERROR: Unsupported or unreadable backup format: $BACKUP_FILE" >&2
            exit 1
        fi
        ;;
esac

if [[ "$TEST_RESTORE" != "true" ]]; then
    echo "PASS: Non-destructive archive check complete (use --test-restore for full PG17 restore drill)."
    exit 0
fi

if ! command -v docker >/dev/null 2>&1; then
    echo "UNVERIFIED_ENV: Docker is not available in this shell for --test-restore."
    echo "Manual command: ./scripts/dr_verify_backup.sh \"$BACKUP_FILE\" --test-restore"
    exit 0
fi

if ! docker info >/dev/null 2>&1; then
    echo "UNVERIFIED_ENV: Docker daemon is not running or not accessible."
    echo "Manual command: sudo ./scripts/dr_verify_backup.sh \"$BACKUP_FILE\" --test-restore"
    exit 0
fi

TMP_PW="$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
echo "[DR] Starting isolated ephemeral PG17 container: $TMP_CONTAINER ($PG_IMAGE)"
docker run -d --name "$TMP_CONTAINER" --network none \
    -e "POSTGRES_USER=postgres" \
    -e "POSTGRES_PASSWORD=$TMP_PW" \
    -e "POSTGRES_DB=omnis_dr_verify" \
    "$PG_IMAGE" >/dev/null

PG_READY=false
for _attempt in $(seq 1 30); do
    if docker exec "$TMP_CONTAINER" pg_isready -U postgres -d omnis_dr_verify >/dev/null 2>&1; then
        PG_READY=true
        break
    fi
    sleep 1
done

if [[ "$PG_READY" != "true" ]]; then
    echo "ERROR: Ephemeral PostgreSQL 17 container failed to become ready." >&2
    exit 1
fi

echo "[DR] Restoring backup ($BACKUP_FORMAT) into isolated database..."
case "$BACKUP_FORMAT" in
    custom)
        docker exec -i "$TMP_CONTAINER" pg_restore -U postgres -d omnis_dr_verify --no-owner --no-privileges --clean --if-exists < "$BACKUP_FILE"
        ;;
    sql_gz)
        gzip -dc "$BACKUP_FILE" | docker exec -i "$TMP_CONTAINER" psql -v ON_ERROR_STOP=1 -U postgres -d omnis_dr_verify >/dev/null
        ;;
    sql)
        docker exec -i "$TMP_CONTAINER" psql -v ON_ERROR_STOP=1 -U postgres -d omnis_dr_verify < "$BACKUP_FILE" >/dev/null
        ;;
esac

echo "[DR] Checking required public tables..."
REQUIRED_TABLES=(
    "users"
    "conversations"
    "messages"
    "goals"
    "rag_memory_64d"
    "tensor_states_8d"
    "zk_audit_ledger"
    "secret_vault"
    "runtime_config"
    "model_registry"
    "prompt_policies"
)
MISSING=0
for tbl in "${REQUIRED_TABLES[@]}"; do
    EXISTS="$(docker exec "$TMP_CONTAINER" psql -At -U postgres -d omnis_dr_verify -c "SELECT to_regclass('public.${tbl}') IS NOT NULL;")"
    if [[ "$EXISTS" != "t" ]]; then
        echo "ERROR: Missing table after restore: public.${tbl}" >&2
        MISSING=$((MISSING + 1))
    fi
done
if [[ "$MISSING" -gt 0 ]]; then
    exit 1
fi
echo "PASS: All ${#REQUIRED_TABLES[@]} required tables are present."

echo "[DR] Checking Alembic version table..."
ALEMBIC_VER="$(docker exec "$TMP_CONTAINER" psql -At -U postgres -d omnis_dr_verify -c "SELECT version_num FROM public.alembic_version LIMIT 1;" 2>/dev/null || true)"
if [[ -n "$ALEMBIC_VER" ]]; then
    echo "PASS: alembic_version = ${ALEMBIC_VER}"
else
    echo "WARNING: public.alembic_version not found or empty."
fi

echo "[DR] Checking public.zk_audit_ledger SHA-256 chain integrity..."
LEDGER_RESULT="$(docker exec "$TMP_CONTAINER" psql -At -U postgres -d omnis_dr_verify <<'SQL'
WITH ordered AS (
    SELECT
        seq_id,
        prev_hash,
        commitment_hash,
        LAG(commitment_hash, 1, 'GENESIS') OVER (ORDER BY seq_id ASC) AS expected_prev,
        encode(
            digest(
                'OMNIS-ZK-PROOF||'
                || prev_hash || '||'
                || query_hash || '||'
                || to_char(r_systemic, 'FM0.0000') || '||'
                || tier || '||'
                || nonce
                || CASE WHEN override_active THEN '||OVERRIDE_ACTIVE' ELSE '' END,
                'sha256'
            ),
            'hex'
        ) AS recomputed_hash
    FROM public.zk_audit_ledger
)
SELECT count(*) || '|' || count(*) FILTER (WHERE prev_hash <> expected_prev OR commitment_hash <> recomputed_hash)
FROM ordered;
SQL
)"
TOTAL_ROWS="${LEDGER_RESULT%%|*}"
BROKEN_ROWS="${LEDGER_RESULT##*|}"
if [[ "${BROKEN_ROWS:-1}" != "0" ]]; then
    echo "ERROR: zk_audit_ledger integrity check FAILED (total=${TOTAL_ROWS}, broken=${BROKEN_ROWS})." >&2
    exit 1
fi
echo "PASS: zk_audit_ledger chain integrity valid (${TOTAL_ROWS} rows, 0 broken)."

if [[ -n "${VAULT_MASTER_KEY:-}" ]]; then
    echo "[DR] Verifying secret_vault decryption count using VAULT_MASTER_KEY (values are never printed)..."
    docker exec -i "$TMP_CONTAINER" psql -At -U postgres -d omnis_dr_verify -c "SELECT row_to_json(t) FROM (SELECT id, provider, encrypted_value FROM public.secret_vault) t;" | python3 - <<'PYEOF'
import json
import sys
from backend.security.vault_crypto import build_vault_aad, decrypt_secret

lines = [line.strip() for line in sys.stdin if line.strip()]
for idx, raw in enumerate(lines, start=1):
    row = json.loads(raw)
    aad = build_vault_aad(provider=row["provider"], entry_id=row["id"])
    val = decrypt_secret(row["encrypted_value"], aad=aad)
    if not val:
        print(f"ERROR: Vault row #{idx} decrypted to empty value.", file=sys.stderr)
        sys.exit(1)
print(f"PASS: Decrypted {len(lines)} secret_vault entries successfully (0 values printed).")
PYEOF
else
    echo "SKIP: VAULT_MASTER_KEY not exported in shell; skipping secret_vault decryption test."
fi

echo "PASS: Disaster Recovery restore verification succeeded."
