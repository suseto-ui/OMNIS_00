# OMNIS by Suseto (`O.M.N.I.S. APEX v4.5.0-GA`) — Protokol testovacího provozu & Go/No-Go Kritéria

Tento dokument definuje závazný postup přípravy, ověření, monitorování a vyhodnocení testovacího provozu (`pilot / staging` na cílové instanci OCI `https://omnisbysuseto.duckdns.org` a Android klientu `versionCode = 450` / `versionName = "4.5.0"`).

---

## 1. Předpoklady testovacího provozu (`Pre-Flight`)

1. **Zdrojová integrita a lokální brány (PC / CI):**
   ```bash
   python3 -m py_compile $(find backend scripts alembic tests -name "*.py")
   ./scripts/pre_deletion_gate.sh
   ./scripts/verify_and_clean_legacy.sh --verify-only
   ruff check backend/ scripts/ tests/
   bandit -r backend/ scripts/ -ll --exclude backend/tests/,backend/test_*.py
   radon cc backend/ -s -nc --total-average -a --max B
   PYTHONPATH=. pytest backend/ tests/ --cov=backend --cov-branch --cov-report=xml:coverage.xml --cov-fail-under=80
   python3 scripts/verify_quality_gate.py --coverage-xml coverage.xml
   ```
2. **Android Unit & Robolectric brána:**
   ```bash
   ./gradlew :app:testDebugUnitTest --no-daemon --stacktrace
   ```
3. **OCI `.env` a tajemství (bez hardcoded hodnot v repozitáři):**
   - `ENV=production`
   - `DATABASE_URL` míří na `omnis_app_rw@db:5432/omnis_db`, `AUDIT_DATABASE_URL` na `omnis_audit_append@db:5432/omnis_db`
   - `SECRET_KEY`, `AUDIT_HMAC_KEY`, `OMNIS_SYNC_API_KEY`, `VAULT_MASTER_KEY`, `ELECTRIC_SECRET` >= 24–64 znaků bez placeholderů
   - `ALLOWED_ORIGINS=https://omnisbysuseto.duckdns.org`, `ALLOWED_ORIGIN_REGEX=` (prázdné)
   - `ADMIN_BOOTSTRAP_TOKEN` (>= 16 znaků) a `BOOTSTRAP_ADMIN_EMAIL` nastaveny pro jednorázovou inicializaci prvního `ADMIN_OPERATOR` účtu (pokud ještě neexistuje)

---

## 2. Fáze ověření na živém OCI serveru (`ubuntu@92.6.161.242` / `/opt/omnis`)

### Krok A — Idempotentní aktualizace & Database-First migrace
- Z Windows PowerShellu:
  ```powershell
  .\scripts\deploy_oci_ps.ps1 -DryRun
  .\scripts\deploy_oci_ps.ps1 -AutoRollbackOnFail
  ```
- Přímo na OCI serveru:
  ```bash
  cd /opt/omnis && ./scripts/deploy_oracle_cloud.sh
  ```
- Povinný výstup: záloha `.sql.gz` před nasazením, zachovaný `VAULT_MASTER_KEY`, úspěšný Alembic upgrade `0001` → `0004` (`0004_iam_users_sessions_quotas`, `alembic_version.version_num` `VARCHAR(64)`, bez `alembic/__init__.py`), `PARITY_1_TO_1=OK`, aktivní pg extensions (`vector`, `age`, `pgcrypto`), immutable triggery na `zk_audit_ledger` (append-only granty `omnis_app_rw` + `omnis_audit_append`), `electric_publication_default` a funkční Caddy proxy `/v1/shape*` -> `electric:3000`.

### Krok B — Živé sondy zdraví, HTTPS & OWASP hlavičky
```bash
BASE="https://omnisbysuseto.duckdns.org"
curl -fsS "${BASE}/livez"
curl -fsS "${BASE}/readyz"
curl -fsS "${BASE}/api/v1/health"
curl -fsS "${BASE}/sync/health/ping"
curl -fsS "${BASE}/api/v1/client-gate"
curl -sI "${BASE}/readyz"
```
**Očekávaný výsledek:**
- `/readyz` vrací `HTTP 200`, `"status": "ready"`, `"database": "connected"`, `"vault": "loaded"`, `"migrations": "applied"`.
- Nešifrovaný HTTP požadavek přes Caddy přesměruje na HTTPS; přímý nešifrovaný požadavek mimo loopback (bez `"testclient"` v produkci) s cizím `Host` vrátí v FastAPI `HTTP 403` (`HTTPS is required in production.`). `GET /download/apk` bez platného JWT vrátí `HTTP 401` a v produkci nikdy nevrací `app-debug.apk`.
- Hlavičky odpovědí přes `Caddyfile` obsahují `Strict-Transport-Security` (**HSTS je nastaveno výhradně v `Caddyfile`, nikoli duplicitně ve FastAPI — `M-12`**) a ostatní OWASP hlavičky (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Content-Security-Policy`, `Permissions-Policy`, `Cross-Origin-Resource-Policy: same-origin` a na `/api/auth/*`, `/api/admin/*`, `/api/v1/admin/*`, `/api/user/*` také `Cache-Control: no-store, max-age=0`) jsou nastaveny i ve FastAPI pro přímý/lokální provoz.

### Krok C — RBAC, Auth Bootstrap & Ochrana proti hrubé síle
1. Neautentizované volání chráněných tras musí vrátit **`401 Unauthorized`**:
   ```bash
   curl -s -o /dev/null -w "%{http_code}\n" "${BASE}/api/v1/config/bootstrap"
   curl -s -o /dev/null -w "%{http_code}\n" "${BASE}/api/v1/admin/vault/keys"
   ```
2. Pokud ještě neexistuje žádný `ADMIN_OPERATOR`, proveďte jednorázový `POST /api/auth/bootstrap-admin` (následné opakování musí vrátit `409 Conflict`).
3. Ověřte, že přihlášení se špatným heslem (> 15 pokusů/min z jedné IP) vrací `HTTP 429` s hlavičkou `Retry-After`.
4. Přihlaste se jako `STANDARD_USER` a ověřte:
   - `GET /api/v1/config/bootstrap` neobsahuje `admin_vault_summary` ani `gemini-3.8-flash`.
   - Volání admin endpointů (`/api/v1/admin/*`) vrátí `403 Forbidden`.

### Krok D — Server Vault, 3-klíčová sekvence a sjednocený katalog 4 cloudových modelů
1. Jako `ADMIN_OPERATOR` otevřete v Android aplikaci **Admin Hub -> Server Vault**:
   - Ověřte viditelnost všech aktivních slotů (maskovaný náhled, nikdy plaintext klíč v odpovědi ani v APK).
   - Otestujte rotaci/přepínání mezi režimem `AUTO` (sekvenční fallback napříč aktivními klíči) a `MANUAL` (`pinned_key_slot`) + volbu `execution_model` ze sjednoceného seznamu 4 cloudových modelů (`gemini-3.5-flash-lite`, `gemini-3.8-flash`, `llama-3.3-70b-versatile`, `openrouter/free`).
   - Ověřte `POST /api/v1/inference/cascade` a `POST /api/v3/omnis/process` s reálným dotazem i zápis do `public.zk_audit_ledger`.

### Krok E — Odolnost proti výpadku & Android Klient (`4.5.0`)
1. Na Android zařízení s nainstalovaným podepsaným APK ověřte:
   - `client-gate` projde pouze pro `versionCode >= 450`.
   - Při simulovaném limitu (`HTTP 429` nebo vyčerpaném slotu) zobrazí klient sdílený 1s odpočet v `ChatStatusBanner` s čestnou indikací bez falešných lokálních odpovědí.
   - `ADMIN_OPERATOR` může provést potvrzené ruční resetování jističe (`operatorOverrideReset`), `STANDARD_USER` během aktivního `429` cooldownu vidí pouze zablokovaný stav.
   - `/api/threads` CRUD a `/api/memory/sync` bezpečně izolují záznamy mezi uživateli (`set_pg_rls_context` + cizí `thread_id` -> `403`).

---

## 3. Monitoring a prahové hodnoty během testovacího provozu

| Metrika / Sonda | Cílová hodnota (Normální stav) | Varování (`WARN`) | Okamžitý zásah (`CRITICAL`) |
| :--- | :--- | :--- | :--- |
| **`GET /readyz`** | `HTTP 200` (`status=ready`) | Občasný timeout > 2 s | Jakékoli `HTTP 503` > 30 s |
| **`db` (PostgreSQL 17)** | Aktivní pool, `pg_isready=0` | Pool > 75 % nebo latence > 250 ms | Selhání `SELECT 1`, výpadek `ag_catalog` |
| **`zk_audit_ledger`** | `/api/audit/ledger/verify` -> `valid=true` | Chybějící zápis při inferenci | Jakákoli inkonzistence hash-řetězce (`valid=false`) |
| **`secret_vault` & Jistič** | Minimálně 1 `ACTIVE` slot, `degraded_mode=false` | `HALF_OPEN` nebo > 10 % chyb `429` | Všechny sloty `OPEN`/`DISABLED` bez zotavení > 5 min |
| **Gunicorn Worker (`--workers 1`)** | Paměť kontejneru < 70 % limitu | Paměť 70–85 % | OOM restart kontejneru `backend` |

### Podmínky okamžitého rollbacku (`No-Go` během pilotu)
- Jakékoli `HTTP 500` na `/api/auth/*`, `/api/v1/inference/cascade` nebo `/api/v3/omnis/process` způsobené DB chybou nebo selháním migrace.
- Porušení integrity `zk_audit_ledger` nebo ztráta dat v paritní tabulce (`post_count < pre_count`).
- Jakýkoli únik tajemství do odpovědi API, logu nebo APK.
- **Postup rollbacku:** návrat na předchozí commit (`git checkout <PREV_SHA>`), obnova zálohovaného `.env` a `docker compose up -d --build` (případně obnova PG17 ze zálohy `backups/omnis_db_pre_deploy_*.sql.gz` před migrací).

---

## 4. Go / No-Go Rozhodovací matice pro uvolnění produkce

| # | Brána / Kritérium | Způsob ověření | Požadovaný stav (`GO`) |
| :-: | :--- | :--- | :--- |
| 1 | **Python Quality & Security Gate** | `py_compile`, `ruff`, `bandit -ll`, `radon cc --max B`, `pytest backend/ tests/ --cov-branch >= 80 %`, `verify_quality_gate.py` | **0 chyb, coverage >= 80 %** |
| 2 | **Schema, Legacy & Vault SHA-256 Gate** | `./scripts/pre_deletion_gate.sh` & `./scripts/verify_and_clean_legacy.sh --verify-only` | **`STATUS: PASS (0 errors)`** |
| 3 | **Android Unit, Robolectric & Signing Gate** | `:app:testDebugUnitTest` (všechny sady vč. `ProductionAuditHardeningTest` a `GeminiApiKeyDiagnosticsTest`), podepsaný keystore pro release tag | **100 % passed, `SIGNING_STATUS=SIGNED`** |
| 4 | **Database Fail-Closed & Migrace** | `test_prod_db_failfast.py`, `test_schema_variable_parity.py`, živý Alembic `0001 -> 0004` (`VARCHAR(64)`) + `PG17` parita 1:1 + `build_pg_ssl_context()` bez `CERT_NONE` | **Bez mock fallbacku v produkci, parita OK** |
| 5 | **OWASP API, TLS, RBAC & Secret Vault** | `test_security_and_db_audit.py`, `curl -sI https://omnisbysuseto.duckdns.org/readyz`, 401/403 RBAC testy | **Všechny OWASP hlavičky přítomny, 0 plaintext klíčů** |
| 6 | **Live Cutover & LLM Kaskáda na OCI** | `./scripts/verify_cutover.sh`, `test_vault_and_remote_config.py`, manuální průchod 3klíčové sekvence | **`/readyz=200`, `client-gate=200`, kaskáda i fallback OK** |

**Pravidlo rozhodnutí:** Produkční spuštění je **GO** výhradně tehdy, pokud jsou splněna **všechna kritéria 1–6 bez výjimky**. Nesplnění jediného kritéria znamená **NO-GO** a návrat ke stabilnímu předchozímu snímku.
