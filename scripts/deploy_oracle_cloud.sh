#!/usr/bin/env bash
# ==============================================================================
# O.M.N.I.S. APEX v4.5.0-GA - Idempotent OCI Production Update (Zero Data Loss)
# Cílový server: ubuntu@92.6.161.242 (/opt/omnis)
# Doména: omnisbysuseto.duckdns.org
# ==============================================================================
set -euo pipefail

TARGET_DIR="/opt/omnis"
LOCK_FILE="/tmp/omnis_deploy.lock"
BACKUP_DIR="${TARGET_DIR}/backups"
PRE_PARITY_FILE="/tmp/omnis_pre_parity.tsv"
POST_PARITY_FILE="/tmp/omnis_post_parity.tsv"
LAST_DUMP_FILE=""
LAST_ENV_BACKUP=""
PREV_GIT_COMMIT=""

exec 200>"$LOCK_FILE"
flock -n 200 || {
    echo "ERROR: Jiná instance aktualizačního skriptu již běží." >&2
    exit 1
}

cleanup_on_error() {
    local exit_code=$?
    if [ "$exit_code" -ne 0 ]; then
        echo "====================================================================" >&2
        echo "ERROR: Aktualizace selhala (exit code: ${exit_code}). Poslední logy:" >&2
        docker compose logs --tail=50 backend db electric caddy 2>/dev/null || true
        echo "--- ROLLBACK POKYNY ---" >&2
        if [ -n "$LAST_ENV_BACKUP" ]; then
            echo "1) Obnova .env: cp '${LAST_ENV_BACKUP}' '${TARGET_DIR}/.env' && chmod 600 '${TARGET_DIR}/.env'" >&2
        fi
        if [ -n "$PREV_GIT_COMMIT" ]; then
            echo "2) Návrat kódu: git checkout '${PREV_GIT_COMMIT}'" >&2
        fi
        if [ -n "$LAST_DUMP_FILE" ]; then
            echo "3) Obnova PG17 DB (jen při porušení dat): gunzip -c '${LAST_DUMP_FILE}' | docker compose exec -T db psql -U postgres omnis_db" >&2
        fi
        echo "4) Restart stabilního stacku: docker compose up -d --remove-orphans" >&2
        echo "====================================================================" >&2
    fi
    rm -f "$PRE_PARITY_FILE" "$POST_PARITY_FILE"
}
trap cleanup_on_error EXIT

echo "===================================================================="
echo "[O.M.N.I.S. APEX v4.5.0-GA] Idempotentní aktualizace běžícího OCI..."
echo "===================================================================="

if [ ! -d "$TARGET_DIR" ]; then
    echo "ERROR: Cílový adresář $TARGET_DIR neexistuje (tento skript aktualizuje běžící OCI)." >&2
    exit 1
fi

cd "$TARGET_DIR"
mkdir -p "$BACKUP_DIR"

if [ -d ".git" ]; then
    PREV_GIT_COMMIT="$(git rev-parse HEAD 2>/dev/null || true)"
fi

FREE_KB=$(df -Pk "$TARGET_DIR" | awk 'NR==2 {print $4}')
if [ "${FREE_KB:-0}" -lt 2097152 ]; then
    echo "ERROR: Nedostatek místa na disku v $TARGET_DIR (vyžadováno >= 2 GB)." >&2
    exit 1
fi

if [ ! -f ".env" ]; then
    echo "ERROR: Chybí produkční soubor ${TARGET_DIR}/.env!" >&2
    exit 1
fi

LAST_ENV_BACKUP="${BACKUP_DIR}/env.bak.$(date +%Y%m%d_%H%M%S)"
cp .env "$LAST_ENV_BACKUP"
chmod 600 .env "$LAST_ENV_BACKUP"

set -a
# shellcheck disable=SC1091
source .env
set +a

validate_secret() {
    local name="$1"
    local min_len="${2:-16}"
    local val="${!name:-}"
    if [ -z "$val" ] || [[ "$val" == replace-with-* ]] || [[ "$val" == your-* ]] || [[ "$val" == \<* ]]; then
        echo "ERROR: Povinný klíč '${name}' v .env chybí nebo obsahuje placeholder!" >&2
        return 1
    fi
    if [ "${#val}" -lt "$min_len" ]; then
        echo "ERROR: Klíč '${name}' je příliš krátký (${#val} < ${min_len} znaků)." >&2
        return 1
    fi
}

echo "[Gate 1/6] Ověřuji povinné klíče v .env (včetně zachování VAULT_MASTER_KEY)..."
KEY_ERRORS=0
for req_key in POSTGRES_PASSWORD POSTGRES_APP_PASSWORD POSTGRES_AUDIT_PASSWORD POSTGRES_SYNC_PASSWORD ELECTRIC_SECRET; do
    validate_secret "$req_key" 16 || KEY_ERRORS=$((KEY_ERRORS + 1))
done
for crypto_key in SECRET_KEY AUDIT_HMAC_KEY OMNIS_SYNC_API_KEY VAULT_MASTER_KEY; do
    validate_secret "$crypto_key" 24 || KEY_ERRORS=$((KEY_ERRORS + 1))
done
if [ "$KEY_ERRORS" -gt 0 ]; then
    echo "ERROR: Validace klíčů selhala (${KEY_ERRORS} chyb)." >&2
    exit 1
fi
echo "PASS: Všechny kryptografické a databázové klíče jsou validní."

echo "[Gate 2/6] Spouštím verifikační závoru (pre_deletion_gate.sh)..."
if [ -f "scripts/pre_deletion_gate.sh" ]; then
    chmod +x scripts/pre_deletion_gate.sh
    bash scripts/pre_deletion_gate.sh
fi

capture_parity_snapshot() {
    local out_file="$1"
    docker compose exec -T db psql -v ON_ERROR_STOP=1 -At -F $'\t' -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" <<'SQL' > "$out_file"
DO $$
DECLARE
    tbl TEXT;
    cnt BIGINT;
    tables_list TEXT[] := ARRAY[
        'users', 'conversations', 'messages', 'goals',
        'rag_memory_64d', 'tensor_states_8d', 'causal_nodes',
        'causal_edges', 'zk_audit_ledger', 'secret_vault',
        'runtime_config', 'model_registry', 'prompt_policies'
    ];
BEGIN
    CREATE TEMP TABLE IF NOT EXISTS _omnis_parity_tmp (tbl TEXT PRIMARY KEY, cnt BIGINT) ON COMMIT DROP;
    TRUNCATE _omnis_parity_tmp;
    FOREACH tbl IN ARRAY tables_list LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('SELECT count(*) FROM public.%I', tbl) INTO cnt;
            INSERT INTO _omnis_parity_tmp(tbl, cnt) VALUES (tbl, cnt);
        ELSE
            INSERT INTO _omnis_parity_tmp(tbl, cnt) VALUES (tbl, -1);
        END IF;
    END LOOP;
END $$;
SELECT tbl, cnt FROM _omnis_parity_tmp ORDER BY tbl;
SQL
}

echo "[Gate 3/6] Pořizuji před-migrační PG17 zálohu a Pre-Parita snímek..."
docker compose up -d db
for i in $(seq 1 40); do
    if docker compose exec -T db pg_isready -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" >/dev/null 2>&1; then
        break
    fi
    sleep 2
done

LAST_DUMP_FILE="${BACKUP_DIR}/omnis_db_pre_deploy_$(date +%Y%m%d_%H%M%S).sql.gz"
docker compose exec -T db pg_dump -U "${POSTGRES_USER:-postgres}" "${POSTGRES_DB:-omnis_db}" | gzip > "$LAST_DUMP_FILE"
ls -1t "${BACKUP_DIR}"/omnis_db_pre_deploy_*.sql.gz 2>/dev/null | tail -n +11 | xargs -r rm -f
capture_parity_snapshot "$PRE_PARITY_FILE"
echo "PASS: Záloha DB (${LAST_DUMP_FILE}) i Pre-Parita snímek uloženy."

echo "[Gate 4/6] Database-First aktualizace: zastavuji backend/electric, aktualizuji schéma a role..."
docker compose stop backend electric 2>/dev/null || true
docker compose build --pull

docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" -f /docker-entrypoint-initdb.d/01-init.sql
docker compose exec -T db bash /docker-entrypoint-initdb.d/02-apply-role-passwords.sh

echo "Spouštím electric, backend a caddy (volumes zachovány)..."
docker compose up -d --remove-orphans

STACK_HEALTHY=0
for i in $(seq 1 45); do
    if docker compose exec -T backend python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/readyz', timeout=3)" >/dev/null 2>&1 \
       && docker compose exec -T electric curl -sf http://127.0.0.1:3000/v1/health >/dev/null 2>&1; then
        STACK_HEALTHY=1
        break
    fi
    sleep 3
done
if [ "$STACK_HEALTHY" -ne 1 ]; then
    echo "ERROR: Služby backend/electric neprošly healthcheckem!" >&2
    exit 1
fi

echo "Synchronizuji SQLAlchemy tabulky, zachovávám Vault klíče a doplňuji chybějící seedy..."
docker compose exec -T backend python3 - <<'PYEOF'
import asyncio
from sqlalchemy import select
from backend.database import init_db, async_session_factory
from backend.models import SecretVaultEntry
from backend.security.vault_crypto import build_vault_aad, decrypt_secret
from backend.vault_config_service import seed_defaults_and_reload_vault

async def sync_and_verify():
    await init_db()
    if async_session_factory is None:
        raise RuntimeError("async_session_factory je None!")
    async with async_session_factory() as session:
        await seed_defaults_and_reload_vault(session)
        res = await session.execute(select(SecretVaultEntry))
        entries = res.scalars().all()
        for entry in entries:
            aad = build_vault_aad(provider=entry.provider, entry_id=entry.id)
            val = decrypt_secret(entry.encrypted_value, aad=aad)
            if not val:
                raise RuntimeError(f"Slot {entry.slot_name} se dešifroval na prázdnou hodnotu!")
        print(f"PASS: Vault dešifrování ověřeno pro {len(entries)} existujících/doplněných slotů.")

asyncio.run(sync_and_verify())
PYEOF

echo "[Gate 5/6] Kontrola Post-Parita snímku, triggerů a replikační publikace..."
capture_parity_snapshot "$POST_PARITY_FILE"
python3 - "$PRE_PARITY_FILE" "$POST_PARITY_FILE" <<'PYEOF'
import sys

def load_map(path):
    res = {}
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            parts = line.strip().split("\t")
            if len(parts) == 2:
                res[parts[0]] = int(parts[1])
    return res

pre = load_map(sys.argv[1])
post = load_map(sys.argv[2])
required_vault = ("secret_vault", "runtime_config", "model_registry", "prompt_policies")
errors = []
for tbl, pre_cnt in pre.items():
    post_cnt = post.get(tbl, -1)
    if post_cnt < 0:
        errors.append(f"Tabulka {tbl} po migraci neexistuje!")
    elif pre_cnt >= 0 and post_cnt < pre_cnt:
        errors.append(f"Ztráta dat v {tbl}: pre={pre_cnt} > post={post_cnt}")
for vt in required_vault:
    if post.get(vt, -1) < 0:
        errors.append(f"Chybí Vault tabulka {vt}")
if errors:
    print("PARITY_ERROR:", "; ".join(errors), file=sys.stderr)
    sys.exit(1)
print("PASS: Datová parita 1:1 potvrzena (žádná ztráta záznamů).")
PYEOF

docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" -c "
SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'age', 'pgcrypto') ORDER BY extname;
SELECT tgname FROM pg_trigger WHERE tgrelid = 'public.zk_audit_ledger'::regclass AND NOT tgisinternal ORDER BY tgname;
SELECT pubname, pg_get_userbyid(pubowner) AS owner FROM pg_publication WHERE pubname = 'electric_publication_default';
"

echo "[Gate 6/6] Finální E2E ověření API, RBAC 401 bran a testů trezoru..."
docker compose exec -T backend python3 -m unittest backend/tests/test_vault_and_remote_config.py -v
curl -fsS http://127.0.0.1:8000/livez >/dev/null
curl -fsS http://127.0.0.1:8000/readyz >/dev/null
curl -fsS http://127.0.0.1:8000/healthz >/dev/null
curl -fsS http://127.0.0.1:8000/api/v1/health >/dev/null
curl -fsS http://127.0.0.1:8000/sync/health/ping >/dev/null
GATE_JSON="$(curl -fsS http://127.0.0.1:8000/api/v1/client-gate)"
echo "Client Gate: ${GATE_JSON}"

UNAUTH_BOOT="$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/config/bootstrap)"
UNAUTH_VAULT="$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/admin/vault/keys)"
if [ "$UNAUTH_BOOT" != "401" ] || [ "$UNAUTH_VAULT" != "401" ]; then
    echo "ERROR: RBAC brána selhala! bootstrap=${UNAUTH_BOOT}, vault=${UNAUTH_VAULT}" >&2
    exit 1
fi

docker compose ps
docker system prune -f >/dev/null 2>&1 || true

echo "===================================================================="
echo "STATUS: IDEMPOTENTNÍ AKTUALIZACE DOKONČENA NA https://${DOMAIN_NAME:-omnisbysuseto.duckdns.org}"
echo "===================================================================="
