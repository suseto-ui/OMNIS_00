# O.M.N.I.S. APEX Audit Export — `fix-round2-pool-router-retry`

- **Audit ID:** `001`
- **Generated (UTC):** `2026-12-25T20:30:59Z` (`20261225-2030`, z `date -u`)
- **Version Transition:** `v4.5.1-GA` -> `v4.6.0-GA` (Android `versionCode = 450`, `versionName = "4.5.0"` ponecháno beze změny do release fáze)
- **Git Status:** workspace není Git repozitář (`fatal: not a git repository`), integrita je ukotvena přes přesné cesty, čísla řádků a SHA-256 kontrolní součty.
- **Release Gate:** **`NO-GO (HOLD)`** (`release_recommendation: NO-GO (HOLD)`)

---

## 1. Shrnutí 8 bodů nápravy (přesné citace `soubor:řádek`)

### Bod 1 — `backend/database.py` + `docker-compose.yml` + `.env.example` (výpočet DB poolu a advisory lock)
- **Příčina:** Pod Gunicorn `--workers 4` je `pool_size=10, max_overflow=10` **per process** (až 80 spojení pro primary + 80 pro audit engine = 160 > výchozí PG17 `max_connections=100`).
- **Změny:**
  - `docker-compose.yml:113-116`: `DB_POOL_SIZE=${DB_POOL_SIZE:-3}`, `DB_MAX_OVERFLOW=${DB_MAX_OVERFLOW:-2}`, `AUDIT_DB_POOL_SIZE=${AUDIT_DB_POOL_SIZE:-1}`, `AUDIT_DB_MAX_OVERFLOW=${AUDIT_DB_MAX_OVERFLOW:-1}`.
  - `.env.example:27-30`: doplněna 100% parita klíčů `DB_POOL_SIZE=3`, `DB_MAX_OVERFLOW=2`, `AUDIT_DB_POOL_SIZE=1`, `AUDIT_DB_MAX_OVERFLOW=1` (vyžadováno testem `test_05_env_example_compose_and_config_parity` v `backend/tests/test_unified_db_integrity.py`).
  - `backend/database.py:188,200,203-204,231,235,325-326`: přidána omezená env helper funkce `_read_bounded_int_env`, parametrizované `_build_engine_kwargs`, `command_timeout` ( výchozí `30s`) pro `asyncpg`, TCP keepalives (`keepalives_idle=30`, `keepalives_interval=10`, `keepalives_count=3`) pro `psycopg`.
  - `backend/database.py:518-522`: ochrana proti ukončení spojení A držícího session-level `pg_advisory_lock` při `idle_session_timeout` (`SELECT set_config('idle_session_timeout', '0', false)`). Preferován jednorázový pre-start migrační krok před startem Gunicorn workerů.

| Složka | Výpočet (per worker × 4) | Max spojení |
| :--- | :--- | ---: |
| API Primary Pool | `4 * (DB_POOL_SIZE=3 + DB_MAX_OVERFLOW=2)` | 20 |
| API Audit Pool | `4 * (AUDIT_DB_POOL_SIZE=1 + AUDIT_DB_MAX_OVERFLOW=1)` | 8 |
| ElectricSQL 1.8.1 | replikační a shape čtení (orientačně) | ~15 |
| LISTEN / advisory lock / admin | vyhrazená rezerva | ~10 |
| **Celkem (rezerva pod PG17 `max_connections=100`)** | **<= 53–61** | **< 100 (bez vyčerpání)** |

### Bod 2 — `backend/routing/adaptive_semantic_router.py` (`IMPLEMENTED_UNWIRED` + izolace cache)
- **Přesný stav:** Směrovač není volán z živé cesty před `assemble_omnis_cognitive_cycle` -> označen jako **`IMPLEMENTED_UNWIRED`** v:
  - `README.md:26`
  - `README.md:103`
  - `DOCUMENTATION.md:176`
  - `DOCUMENTATION.md:243`
- **Izolace `OmnisSemanticCache` (`backend/routing/adaptive_semantic_router.py:10,87-89,97-98,111,181-186,202-207`):** rozšířen o `domain_context`, `embedding_model_id` a `embedding_dim` (vedle `policy_version` a RBAC/`user_id`), včetně kontroly shody délky vektoru s `embedding_dim`.

### Bod 3 — `HttpResponseTelemetry.kt` + `OmnisCircuitBreaker.kt` + `backend/app/llm_cascade.py` (`Retry-After` & `HALF_OPEN`)
- `app/src/main/java/com/example/gateway/HttpResponseTelemetry.kt:26,28,58,116,120`:
  - `BURST_MAX_RETRY_AFTER_SEC = 300L`, `DAILY_QUOTA_MAX_RETRY_AFTER_SEC = 86_400L`.
  - Hodnoty `Retry-After > 86400` u `DAILY_QUOTA` se ořezávají přes `.coerceIn(minBound, maxBound)` (pád na `15L` pouze pro neparsovatelné/záporné/chybějící hodnoty).
  - Při chybějící hlavičce `X-Omnis-Retry-Scope` a velkém `Retry-After > 300s` loguje varování (`java.util.logging.Logger.getLogger("HttpResponseTelemetry").warning(...)`).
- `app/src/main/java/com/example/gateway/OmnisCircuitBreaker.kt:97-99,304,442-446,466`:
  - Explicitní konstanty `BURST_MAX_RETRY_AFTER_SEC = 300L` a `DAILY_QUOTA_MAX_RETRY_AFTER_SEC = 86_400L` s helperem `maxRetryAfterForScope(retryScope)`.
- `backend/app/llm_cascade.py:78,86,97,99,138,144-151,161,173,187,1136,1156,1181,1202,1221,1249,1308,1330`:
  - Explicitní varování na řádku `:78`, že `threading.RLock` synchronizuje výhradně vlákna uvnitř jednoho Gunicorn workeru.
  - Stale-lock auto-release pro `HALF_OPEN` probe (`half_open_probe_timeout_seconds = 45.0`, `half_open_probe_started_at`).
  - Oba průchody volání slotu chráněny bloky `finally:` (`:1202`, `:1308`) uvolňujícími probe lock i při výjimce / `CancelledError`.
  - Pole `retry_scope` přidáno do `provider_summary`.

### Bod 4 — `backend/security/rate_limit_guard.py` (`pg_notify` + `LISTEN`)
- `backend/security/rate_limit_guard.py:536,583,601,638,666`:
  - `SharedProviderBreakerCache` (`:536`)
  - `emit_breaker_updated_notify` (`:583`)
  - `persist_shared_breaker_state` (`:601`)
  - `reload_provider_breaker_state_from_conn` (`:638`)
  - `async def listen_provider_breaker_updates` (`:666`) s plným reloadem `public.provider_breaker_state` při každém připojení i reconnectu.

### Bod 5 — ElectricSQL `HTTP 409` / `must-refetch` (`OmnisApiGatewayClient.kt` + Robolectric test)
- `app/src/main/java/com/example/data/sync/OmnisApiGatewayClient.kt:177,183,230,250-289`:
  - Resetuje pouze read-only shape kurzor (`lastShapeHandle = null`, `lastShapeOffset = "-1"`, čítač `shapeResnapshotCount`) a zachovává `omnis_sync_outbox`.
  - **Dodatečná oprava kompilace Kotlin:** odstraněn experimentální `break` uvnitř inline lambdy `.use { ... }`; `.use` nyní vrací `Boolean` (`shouldRetry`), díky čemuž se HTTP spojení uzavře před `kotlinx.coroutines.delay(...)` a `break` probíhá vně lambdy.
- `app/src/test/java/com/example/data/sync/OmnisApiGatewayClientResnapshotTest.kt:18,28-56`:
  - **Dodatečné opravy testu:** `@Config(sdk = [35], packageName = "com.example")` (shoda s `robolectric = "4.14.1"` v `gradle/libs.versions.toml:19`), `entityId = 4091L`, `db.outboxDao().insertIgnore(...)`, `db.outboxDao().getPendingEntries(10)`.

### Bod 6 — `0007_dual_space_hybrid_rag.py` + `backend/db/init.sql` + `scripts/verify_hnsw_explain.py`
- `alembic/versions/0007_dual_space_hybrid_rag.py:38,40,42,98,131`: `STRICT`, `SET search_path = pg_catalog, public`, explicitní `'public.unaccent'::regdictionary`, provozní varování o `SHARE` locku u `CREATE INDEX` uvnitř Alembic transakce a destrukčním `downgrade()`.
- `backend/db/init.sql:648,650,652`: shodná tvrzená definice `public.omnis_unaccent_simple(text)` a dokumentace rozdílu `rag_memory_64d` vs `vector_memories`.
- `scripts/verify_hnsw_explain.py:50,215`: přidána `build_index_validity_check_sql()` (`pg_index.indisvalid` / `indisready`) a CLI přepínač `--print-validity-sql`.

### Bod 7 — `scripts/reencrypt_secret_vault_v2.py` + `scripts/verify_ssot_manifest.py` + grep audit
- `scripts/reencrypt_secret_vault_v2.py:50-54,78,129-130`:
  - Fail-closed kontrola `VAULT_MASTER_KEY != SECRET_KEY` při `--allow-legacy-derived-kek`.
  - `stmt = stmt.with_for_update()` (`:78`) při zápisu.
  - Atomický `await session.rollback()` a `RuntimeError` při selhání libovolného řádku (`:129-130`).
- `scripts/verify_ssot_manifest.py:264`: `_check_version_drift_across_artifacts` hlídá konzistenci `v4.6.0-GA` napříč CI, `metadata.json`, `_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json` (`:2` -> `"topology_version": "4.6.0-GA"`) a hlavičkou `README.md`.
- **Nálezy `grep -nE "gemma4|ollama|v4\.5"` ve 3 starších dokumentech (historické / k pozdější archivaci):**
  - `DEPLOYMENT_FREE_NON_GCP.md`: `:1, :9, :158, :354` (odkazy na `v4.5.0-GA`, na `:354` stará poznámka o in-memory `--workers 1 --threads 4`).
  - `RELEASE_CHECKLIST_V4_5_0.md`: `:1, :40, :60, :62, :65, :66` (historický checklist `v4.5.0-rc1`; `:62` uvádí `0001 -> 0004`).
  - `AUDIT_AND_REMEDIATION_REPORT.md`: `:1, :3, :7, :12, :29, :31, :83` (historický report potvrzující odstranění `gemma4`/`ollama`).

### Bod 8 — `AkgeTensorKernel.kt` + `RefusalLadderEngine.kt` + `BadgeTriggerManager.kt`
- `app/src/main/java/com/example/engine/AkgeTensorKernel.kt:117,159,176,178,412,418-420`: zachována konečná validace `safeEntropy` bez tichého skrývání nevalidních vstupů; `classifyEntropyStatus` blokuje `>= 2.08f`.
- `app/src/main/java/com/example/gateway/RefusalLadderEngine.kt:55`: srovnána KDoc specifikace na striktní `S < 2.08 natů`.
- `app/src/main/java/com/example/ui/user/BadgeTriggerManager.kt:173-176,183,185`: KDoc explicitně přiznává, že lokální `SHA256:<28_HEX>` s konstantou `GENESIS` je samostatný otisk, nikoli provázaný hash-chain ani ZK-SNARK.

---

## 2. SHA-256 kotvy `_OMNIS_VAULT/` (Gate 2)

`scripts/pre_deletion_gate.sh` ověřuje přesně těchto 7 uzlů (`00_TOPOLOGY_GRAPH.json` není self-hashován):

| Soubor | SHA-256 |
| :--- | :--- |
| `_OMNIS_VAULT/01_EPISTEMIC_PLANE/entities_registry.json` | `cff937b3bdf5ee05c1f0a5a98a1a9762729978f40d257c6e69fe2bf8c96b6b13` |
| `_OMNIS_VAULT/02_SYNTHETIC_PLANE/apex_impact_matrices.json` | `cf540bcfac067ddfdf3940a30586a4480843d1979291aea8883a37df25ada250` |
| `_OMNIS_VAULT/03_PRAXEOLOGICAL_PLANE/code_artifacts/OmnisOrchestrator.kt` | `a424697851cb0d3d31fce437e8901816793567b5443df94c4652c4a9a85f882d` |
| `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/defect_registry.md` | `743ef1fa985db175482abd5e7c59c05e0f47751b9eb26899792662d2675672f6` |
| `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/remediation_blueprints.md` | `f96ccd3b444474ab22bcba4fff4e294e19768563c5d50ed961cf1816ff20e627` |
| `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/impact_verifications.md` | `42ecc4e8d82989d78dc5ca0749f6a10b1705b5a10e6c39dcbc38450277af173f` |
| `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/execution_roadmap.md` | `eb636b80d2b28f2d87aa143ce9278f9799dc3bb74af46a4204ddbbcb928b3643` |

---

## 3. Poctivé výsledky verifikace

| Příkaz / Kontrola | Výsledek | Poznámka |
| :--- | :--- | :--- |
| `bash scripts/pre_deletion_gate.sh` | **PASS (0 errors)** | Gate 1, 2 (7/7 SHA-256), 3A (17/17 stdlib testů), 4 PASS; Gate 3B **SKIP** (lokální shell bez `fastapi`/`sqlalchemy`/`aiosqlite`). |
| `compile_applet` | **PASS** | `Build succeeded - the applet is compiled` po opravě `break` v `.use {}`. |
| `./gradlew :app:testDebugUnitTest --tests "com.example.gateway.HttpResponseTelemetryParserTest" --tests "com.example.data.sync.OmnisApiGatewayClientResnapshotTest" --no-daemon` | **PASS (6/6)** | Oba testy `OmnisApiGatewayClientResnapshotTest` a všechny 4 testy `HttpResponseTelemetryParserTest` prošly po opravě DAO signatur a `@Config(sdk = [35])`. |
| `python3 -m py_compile` (změněné `.py`) | **PASS** | Ověřeno bez syntaktických chyb. |
| `python3 scripts/verify_ssot_manifest.py` | **PASS** | `v4.6.0-GA`, 4 modely, 26 tras, 0 drift issues. |
| `python3 scripts/verify_hnsw_explain.py --self-test` | **PASS** | `indisvalid` SQL OK, `p95=11.4ms < 25.0ms`. |
| `python3 -m unittest tests/test_p0_p1_lock_and_vault_hardening.py -v` | **OK (7 ran, 4 skipped)** | 4 testy vyžadují plný backend stack (běží v CI / kontejneru). |
| `python3 -m unittest tests/test_phase4_router_and_dual_space_rag.py -v` | **OK (4/4)** | PASS. |
| PostgreSQL 17 / ElectricSQL / FastAPI live integrace | **NOT_RUN (lokální omezení)** | Důvod pro ponechání **Release Gate = `NO-GO (HOLD)`**. |

---

## 4. Doporučené CI příkazy

```bash
#!/usr/bin/env bash
set -euo pipefail

git update-index --chmod=+x scripts/*.sh scripts/verify_*.py
python3 scripts/verify_ssot_manifest.py
bash scripts/pre_deletion_gate.sh
pytest backend/tests/ tests/test_p0_p1_lock_and_vault_hardening.py tests/test_phase4_router_and_dual_space_rag.py -v
./gradlew :app:testDebugUnitTest --tests "com.example.gateway.HttpResponseTelemetryParserTest" --tests "com.example.data.sync.OmnisApiGatewayClientResnapshotTest" --no-daemon
```
