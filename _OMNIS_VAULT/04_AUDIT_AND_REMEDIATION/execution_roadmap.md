# `[STEP-001]` Fázovaný Exekuční Plán a Produkční Roadmapa (Gate-Driven Delivery)

## Fáze 1: Databázová & Docker Konsolidace (`GATE-1`)
1. Sjednocení `backend/db/init.sql` (obsahuje `vector`, `age`, `pgcrypto`, všechny produkční tabulky, `retraction_watch_blacklist`, `causal_nodes`, `causal_edges`, RLS a `electric_publication_default`).
2. Oprava `docker-compose.yml`: doplnění `healthcheck` pro `electric` a `backend`, přidání `-c max_slot_wal_keep_size=2GB`, připojení `./backend/db/init.sql`.
3. **Verifikace:** `python3 -m unittest backend/tests/test_unified_db_integrity.py`.

## Fáze 2: Backend, Závislosti, Server Vault & Skripty (`GATE-2`)
1. Synchronizace `backend/requirements.txt` s `requirements.txt` (bez `google-cloud-firestore`, `firebase-admin`, `google-cloud-secret-manager`; zachování `sqlalchemy[asyncio]`, `greenlet`, `asyncpg`, `pgvector`, `cryptography`).
2. Úprava konfigurace v `backend/config.py`, `backend/vault_config_service.py` a `backend/remote_config_router.py` pro Zero-Secret tenkého klienta (`secret_vault`, `runtime_config`, `model_registry`, `prompt_policies`, `/api/v1/client-gate`, `/api/v1/config/bootstrap`, `/api/v1/inference/*`).
3. Ověření produkčních skriptů `scripts/pre_deletion_gate.sh`, `scripts/test_database_connectivity.py`, `scripts/deploy_oci_ps.ps1`, `scripts/deploy_oracle_cloud.sh`, `scripts/ingest_open_data.py` a `scripts/verify_cutover.sh`.
4. **Verifikace:** `python3 -m py_compile $(find backend scripts -name "*.py")` a `./scripts/pre_deletion_gate.sh`.

## Fáze 3: Vault Index Integrita, Dokumentace & UI Texty (`GATE-3`)
1. Synchronizace všech indexovaných artefaktů v `_OMNIS_VAULT/` na verzi `v4.5.0-GA` (Room **v19**, 26 `OmnisTab` tras, Zero-Secret Server Vault, kompletní tabulky PG17) a přepočet reálných SHA-256 kontrolních součtů v `00_OMNIS_MASTER_INDEX.md` a `00_TOPOLOGY_GRAPH.json`.
2. Aktualizace `README.md`, `DOCUMENTATION.md`, `DEPLOYMENT_FREE_NON_GCP.md`, in-app nápovědy a diagnostiky dle aktuálního stavu online-only PostgreSQL 17 + Server Vault stacku a konsolidovaných CI/CD workflow.
3. **Verifikace:** Kontrola existence a SHA-256 shody všech uzlů v `test_unified_db_integrity.py` i `./scripts/pre_deletion_gate.sh`.

## Fáze 4: Android Verifikace & Idempotentní OCI Uzávěra (`GATE-4`)
1. Konsolidace CI workflow do `.github/workflows/production-ci-cd.yml` a `.github/workflows/deploy.yml` (Tag Release `v*.*.*` + OCI Ampere Deploy).
2. Spuštění všech Android unit a Robolectric testů (`gradle :app:testDebugUnitTest --no-daemon` s izolací `forkEvery = 12`) a plná kompilace (`compile_applet`).
3. Idempotentní aktualizace živého OCI stacku přes `scripts/deploy_oci_ps.ps1` nebo `./scripts/deploy_oracle_cloud.sh` (automatická záloha DB + zachování Server Vault klíčů + parity testy) a koncová kontrola přes `./scripts/verify_cutover.sh`.
