#!/usr/bin/env bash
# ==============================================================================
# O.M.N.I.S. APEX v4.5.0-GA — Oracle Cloud ARM64 / x86_64 Production Deployment
# Cílový server: ubuntu@92.6.161.242 (/opt/omnis)
# Doména: omnisbysuseto.duckdns.org
# ==============================================================================
set -euo pipefail

TARGET_DIR="/opt/omnis"
LOCK_FILE="/tmp/omnis_deploy.lock"
BACKUP_DIR="${TARGET_DIR}/backups"

# Prevence souběžného spuštění duplicitních nasazovacích skriptů
exec 200>"$LOCK_FILE"
flock -n 200 || {
    echo "ERROR: Jiná instance nasazovacího skriptu již běží." >&2
    exit 1
}

cleanup_on_error() {
    local exit_code=$?
    if [ "$exit_code" -ne 0 ]; then
        echo "====================================================================" >&2
        echo "ERROR: Nasazení selhalo (exit code: ${exit_code}). Poslední logy kontejnerů:" >&2
        docker compose logs --tail=50 backend db electric caddy 2>/dev/null || true
        echo "====================================================================" >&2
    fi
}
trap cleanup_on_error EXIT

echo "===================================================================="
echo "[O.M.N.I.S. APEX v4.5.0-GA] Zahajuji produkční nasazení na OCI..."
echo "===================================================================="

# 1. Kontrola oprávnění, adresáře a volného místa na disku
if [ ! -d "$TARGET_DIR" ]; then
    echo "Vytvářím cílový adresář $TARGET_DIR..."
    sudo mkdir -p "$TARGET_DIR"
    sudo chown -R "$USER:$USER" "$TARGET_DIR"
fi

cd "$TARGET_DIR"
mkdir -p "$BACKUP_DIR"

FREE_KB=$(df -Pk "$TARGET_DIR" | awk 'NR==2 {print $4}')
if [ "${FREE_KB:-0}" -lt 2097152 ]; then
    echo "ERROR: Nedostatek místa na disku v $TARGET_DIR (vyžadováno >= 2 GB, volné: $((FREE_KB/1024)) MB)." >&2
    exit 1
fi

# 2. Záloha a striktní validace .env klíčů (Zero-Secret + Server Vault)
if [ ! -f ".env" ]; then
    echo "ERROR: Chybí produkční soubor ${TARGET_DIR}/.env! Nejprve jej vygenerujte z .env.example nebo přes deploy_oci_ps.ps1." >&2
    exit 1
fi

cp .env "${BACKUP_DIR}/env.bak.$(date +%Y%m%d_%H%M%S)"
chmod 600 .env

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

echo "[Gate 1/6] Ověřuji všechny povinné produkční klíče v .env..."
KEY_ERRORS=0
for req_key in POSTGRES_PASSWORD POSTGRES_APP_PASSWORD POSTGRES_AUDIT_PASSWORD POSTGRES_SYNC_PASSWORD ELECTRIC_SECRET; do
    validate_secret "$req_key" 16 || KEY_ERRORS=$((KEY_ERRORS + 1))
done
for crypto_key in SECRET_KEY AUDIT_HMAC_KEY OMNIS_SYNC_API_KEY VAULT_MASTER_KEY; do
    validate_secret "$crypto_key" 24 || KEY_ERRORS=$((KEY_ERRORS + 1))
done
if [ "$KEY_ERRORS" -gt 0 ]; then
    echo "ERROR: Validace klíčů selhala (${KEY_ERRORS} chyb). Upravte .env a opakujte nasazení." >&2
    exit 1
fi
echo "PASS: Všechny kryptografické a databázové klíče (včetně VAULT_MASTER_KEY) jsou validní."

# 3. Spuštění verifikační závory před buildem
echo "[Gate 2/6] Spouštím verifikační závoru (pre_deletion_gate.sh)..."
if [ -f "scripts/pre_deletion_gate.sh" ]; then
    chmod +x scripts/pre_deletion_gate.sh
    bash scripts/pre_deletion_gate.sh
fi

# 4. Záloha stávající PostgreSQL 17 databáze před migrací (pokud běží)
echo "[Gate 3/6] Kontrola a bezpečnostní záloha PostgreSQL 17 před migrací..."
if docker compose ps --status running 2>/dev/null | grep -q "omnis_pg17\|db"; then
    DUMP_FILE="${BACKUP_DIR}/omnis_db_pre_deploy_$(date +%Y%m%d_%H%M%S).sql.gz"
    echo "Vytvářím zálohu stávající DB do ${DUMP_FILE}..."
    docker compose exec -T db pg_dump -U "${POSTGRES_USER:-postgres}" "${POSTGRES_DB:-omnis_db}" | gzip > "$DUMP_FILE"
    ls -1t "${BACKUP_DIR}"/omnis_db_pre_deploy_*.sql.gz 2>/dev/null | tail -n +11 | xargs -r rm -f
    echo "PASS: Databázová záloha uložena."
else
    echo "INFO: DB kontejner zatím neběží (čistá instalace nebo zastavený stack)."
fi

# 5. Sestavení a spuštění DB + idempotentní aktualizace schématu a rolí
echo "[Gate 4/6] Sestavuji obrazy a spouštím PostgreSQL 17..."
docker compose build --pull
docker compose up -d db

echo "Čekám na připravenost PostgreSQL 17..."
DB_READY=0
for i in $(seq 1 40); do
    if docker compose exec -T db pg_isready -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" >/dev/null 2>&1; then
        DB_READY=1
        break
    fi
    sleep 2
done
if [ "$DB_READY" -ne 1 ]; then
    echo "ERROR: PostgreSQL 17 nenaběhl v časovém limitu." >&2
    exit 1
fi

echo "Aplikuji PostgreSQL 17 schéma (01-init.sql + Vault tabulky) a hesla rolí..."
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" -f /docker-entrypoint-initdb.d/01-init.sql
docker compose exec -T db bash /docker-entrypoint-initdb.d/02-apply-role-passwords.sh

# 6. Spuštění celého stacku (db, electric, backend, caddy) a migrace ORM/Vault
echo "[Gate 5/6] Spouštím celý produkční stack (electric, backend, caddy)..."
docker compose up -d --remove-orphans

echo "Čekám na healthcheck všech kontejnerů..."
STACK_HEALTHY=0
for i in $(seq 1 40); do
    if docker compose exec -T backend python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/healthz', timeout=3)" >/dev/null 2>&1 \
       && docker compose exec -T electric curl -sf http://127.0.0.1:3000/v1/health >/dev/null 2>&1; then
        STACK_HEALTHY=1
        break
    fi
    echo "Čekám na healthcheck služeb ($i/40)..."
    sleep 3
done
if [ "$STACK_HEALTHY" -ne 1 ]; then
    echo "ERROR: Služby backend/electric neprošly healthcheckem." >&2
    exit 1
fi

echo "Synchronizuji SQLAlchemy tabulky, migrace sloupců a Server Vault seedy..."
docker compose exec -T backend python3 - <<'PYEOF'
import asyncio
from backend.database import init_db, async_session_factory
from backend.vault_config_service import seed_defaults_and_reload_vault

async def sync_all():
    await init_db()
    if async_session_factory is not None:
        async with async_session_factory() as session:
            await seed_defaults_and_reload_vault(session)

asyncio.run(sync_all())
print("PASS: ORM schema & encrypted server vault synchronized.")
PYEOF

# Ověření tabulek a rozšíření v PostgreSQL 17
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-omnis_db}" -c "
SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'age', 'pgcrypto') ORDER BY extname;
SELECT table_name FROM information_schema.tables
 WHERE table_schema = 'public'
   AND table_name IN ('users', 'secret_vault', 'runtime_config', 'model_registry', 'prompt_policies', 'zk_audit_ledger', 'rag_memory_64d', 'tensor_states_8d', 'messages', 'goals')
 ORDER BY table_name;
"

# 7. Finální E2E ověření HTTP/RBAC endpointů
echo "[Gate 6/6] Ověřuji produkční API endpointy a Zero-Secret RBAC brány..."
curl -fsS http://127.0.0.1:8000/healthz >/dev/null
curl -fsS http://127.0.0.1:8000/api/v1/health >/dev/null
curl -fsS http://127.0.0.1:8000/sync/health/ping >/dev/null
GATE_JSON="$(curl -fsS http://127.0.0.1:8000/api/v1/client-gate)"
echo "Client Gate: ${GATE_JSON}"

UNAUTH_CODE="$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/config/bootstrap)"
if [ "$UNAUTH_CODE" != "401" ]; then
    echo "ERROR: /api/v1/config/bootstrap bez tokenu vrátil HTTP ${UNAUTH_CODE} místo 401!" >&2
    exit 1
fi

docker compose ps
docker system prune -f >/dev/null 2>&1 || true

echo "===================================================================="
echo "STATUS: DEPLOYMENT v4.5.0-GA ÚSPĚŠNĚ DOKONČEN NA https://${DOMAIN_NAME:-omnisbysuseto.duckdns.org}"
echo "===================================================================="
