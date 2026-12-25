# O.M.N.I.S. APEX — Audit Export Round 3 (`fix-round3-locks-listen-reg`)

- **AUDIT_RUN:** `002`
- **TIMESTAMP_UTC:** `2026-12-25T21:52:03Z` (`20261225-2152`)
- **MODE:** `FIX_ROUND3_LOCKS_LISTEN_REG`
- **PREVIOUS_REPORT:** `001_20261225-2030_fix-round2-pool-router-retry.md`
- **RELEASE_RECOMMENDATION:** `BLOCK_RELEASE` (ekvivalent `NO-GO / HOLD`)
- **COUNTS:** `{"python_unittest_total": 78, "python_unittest_passed": 54, "python_unittest_failed": 0, "python_unittest_skipped": 24, "robolectric_passed": 7, "robolectric_failed": 0, "gate3a_passed": 17, "ssot_drift_issues": 0, "tools_not_installed_in_sandbox": 6}`
- **INSPECTED_FILES:** `backend/database.py`, `docker-compose.yml`, `backend/security/rate_limit_guard.py`, `backend/main.py`, `backend/graph/age_repository.py`, `backend/app/llm_cascade.py`, `app/src/main/java/com/example/gateway/HttpResponseTelemetry.kt`, `app/src/main/java/com/example/gateway/OmnisCircuitBreaker.kt`, `app/src/main/java/com/example/data/sync/OmnisApiGatewayClient.kt`, `app/src/test/java/com/example/data/sync/OmnisApiGatewayClientResnapshotTest.kt`, `scripts/reencrypt_secret_vault_v2.py`, `tests/test_reencrypt_secret_vault_v2.py`, `alembic/versions/0006_rate_limit_and_breaker.py`, `alembic/versions/0007_dual_space_hybrid_rag.py`, `backend/db/init.sql`, `scripts/verify_hnsw_explain.py`, `scripts/verify_cutover.sh`, `app/src/main/java/com/example/engine/AkgeTensorKernel.kt`, `app/src/main/java/com/example/ui/components/BadgeUnlockedHudNotification.kt`, `app/src/main/java/com/example/ui/user/BadgeTriggerManager.kt`, `scripts/verify_ssot_manifest.py`, `DEPLOYMENT_FREE_NON_GCP.md`, `tests/test_phase5_chaos_and_cutover.py`
- **MISSING_FILES:** `["live PostgreSQL 17 / ElectricSQL 1.8.1 runtime evidence (psql not installed in sandbox)", "CI full-stack Python integration logs (fastapi, sqlalchemy, pydantic, cryptography, python-jose, passlib)", "git history (.git directory absent in sandbox)"]`

---

## 1. Tabulka invariantů `INV-01` .. `INV-12`

| ID | Invariant | Stav | Důkaz (`soubor:řádek` / test) |
| :--- | :--- | :--- | :--- |
| `INV-01` | Verzování `v4.5.1-GA` -> `v4.6.0-GA` (Android `versionCode = 450`) | `PASS` | `scripts/verify_ssot_manifest.py` (`0 drift issues`), `AkgeTensorKernel.kt:104`, `llm_cascade.py:2`, `DOCUMENTATION.md:3`, `README.md` |
| `INV-02` | Kanonický katalog 4 cloudových modelů bez `gemma4`/`ollama` v aktivním kódu | `PASS` | `verify_ssot_manifest.py` (`models=4`), `verify_and_clean_legacy.sh --verify-only` PASS |
| `INV-03` | Dual-scope `Retry-After` (`BURST [5,300]`, `DAILY_QUOTA [5,86400]`, default `15s`) | `PASS` | `HttpResponseTelemetry.kt:95-123`, `OmnisCircuitBreaker.kt:442-475`, `HttpResponseTelemetryParserTest` 4/4 PASS |
| `INV-04` | 8 ortogonálních os & `H_w` s `w_min = 0.04` a `S < 2.08` | `PASS` | `AkgeTensorKernel.kt:112-117,176-181,412-420`, `test_phase2_semantic_8d_and_gates` PASS |
| `INV-05` | Zero-Secret klient, `secret_vault` AES-256-GCM + 32B KEK byte check + atomic rollback | `PARTIAL` | `scripts/reencrypt_secret_vault_v2.py:53-60,90-149`, `test_reencrypt_secret_vault_v2` 3/3 PASS; živé PG17 a `cryptography` běh `NOT_RUN` (CI) |
| `INV-06` | `OMNIS-ZK-PROOF||` poctivě označen jako hash-chain / lokální badge otisk | `PASS` | `BadgeUnlockedHudNotification.kt:176`, `BadgeTriggerManager.kt:88-90,173-176` |
| `INV-07` | Maintenance engine bez 30s `command_timeout`, `asyncpg` keepalives, `RESET idle_session_timeout` | `PASS` | `backend/database.py:200-275,517-545` |
| `INV-08` | `HALF_OPEN` single-probe lock odolný proti ABA race + timeout `60s > 45s` | `PASS` | `backend/app/llm_cascade.py:40,86,125-178,1118-1208,1294-1315`, `test_phase5_chaos_and_cutover` PASS |
| `INV-09` | Multi-worker `--workers 4`, `LISTEN` mimo pool, `0006` trigger bez double-NOTIFY, `0007` `IMMUTABLE` | `PARTIAL` | `age_repository.py:438` wired; `rate_limit_guard.py:601-688` = `IMPLEMENTED_UNWIRED` (`emit_explicit_notify=False`); `0007:34-43` & `init.sql:644-653` `IMMUTABLE` |
| `INV-10` | ElectricSQL `HTTP 409` / `must-refetch` bounded retry bez smazání `omnis_sync_outbox` | `PARTIAL` | `OmnisApiGatewayClient.kt:172-298`, `OmnisApiGatewayClientResnapshotTest` 3/3 PASS; aplikační mazání serverem smazaných řádků a perzistence `lastShapeHandle` = pending |
| `INV-11` | `DEPLOYMENT_FREE_NON_GCP.md` označen jako historický bez nebezpečného `--workers 1` | `PASS` | `DEPLOYMENT_FREE_NON_GCP.md:1-3,354` |
| `INV-12` | Plná sandbox regrese + explicitní evidence chybějících nástrojů | `PARTIAL` | 78 unittest (`54 OK / 24 SKIP`), 7/7 Robolectric PASS, `BLOCK_RELEASE` pro chybějící PG17/`pytest`/`ruff`/`bandit`/`radon`/`detekt` |

---

## 2. Detailní nálezy a doslovné citace (Body 1–5)

### Bod 1 — `backend/database.py` & `docker-compose.yml`

Opraveno:
- `command_timeout = 30s` se **již neuplatňuje** na Alembic DDL (`HNSW CREATE INDEX CONCURRENTLY`) ani na `reencrypt_secret_vault_v2.py` — oba používají `create_maintenance_async_engine(..., command_timeout_sec=None)`.
- `asyncpg` TCP keepalives nastaveny podporovanými PostgreSQL session GUCs v `server_settings` (bez neplatných `keepalives_idle` kwargs).
- `RESET idle_session_timeout` spuštěn v bloku `finally` nad `lock_conn` a celý `maint_engine` je v `finally` dispoznut.

Doslovný výpis (`backend/database.py:229-243,254-275,517-545`):
```python
        if "asyncpg" in url:
            if command_timeout_sec is not None:
                effective_timeout = (
                    float(_read_bounded_int_env("DB_COMMAND_TIMEOUT_SEC", int(command_timeout_sec), min_value=5, max_value=120))
                    if use_env_command_timeout
                    else float(command_timeout_sec)
                )
                connect_args["command_timeout"] = effective_timeout
            connect_args["server_settings"] = {
                "application_name": application_name,
                "tcp_keepalives_idle": "30",
                "tcp_keepalives_interval": "10",
                "tcp_keepalives_count": "3",
            }
```
```python
            maint_engine = create_maintenance_async_engine(DATABASE_URL, application_name="omnis_alembic_lock")
            try:
                async with maint_engine.connect() as raw_lock_conn:
                    lock_conn = await raw_lock_conn.execution_options(isolation_level="AUTOCOMMIT")
                    await lock_conn.execute(text("SELECT set_config('idle_session_timeout', '0', false)"))
                    try:
                        await run_with_advisory_lock(
                            lock_conn,
                            ALEMBIC_MIGRATION_LOCK_ID,
                            lambda: _run_migrations_and_concurrent_indexes(lock_conn),
                            timeout_sec=DEFAULT_MIGRATION_LOCK_TIMEOUT_SEC,
                        )
                    finally:
                        try:
                            await lock_conn.execute(text("RESET idle_session_timeout"))
                        except Exception as reset_err:
                            logger.debug("RESET idle_session_timeout skipped on closed/broken lock connection: %s", reset_err)
            finally:
                await maint_engine.dispose()
```

- **Dedikovaná `LISTEN` spojení mimo `DB_POOL_SIZE = 3`:**
  - `LISTEN omnis_graph_invalidated`: **`WIRED`** — `backend/main.py:411` volá `age_repo.start_invalidation_listener(db_url)` a `backend/graph/age_repository.py:438` otevírá samostatné `asyncpg.connect(dsn, **conn_kwargs)` mimo pool.
  - `LISTEN omnis_breaker_updated`: **`IMPLEMENTED_UNWIRED`** — `backend/security/rate_limit_guard.py:688` otevírá samostatné `asyncpg.connect(raw_dsn, ssl=ssl_ctx)` mimo pool, ale není dosud voláno z `backend/main.py`.
- **Limit poolu `ElectricSQL 1.8.1` v `docker-compose.yml:59-82`:** není v `docker-compose.yml` explicitně nastaven (`ELECTRIC_DB_POOL_SIZE` chybí — platí výchozí hodnota kontejneru `electricsql/electric:1.8.1`). Komentář v `docker-compose.yml:112` a `backend/database.py:213` byl opraven tak, aby neuváděl nepotvrzené `~15`.

### Bod 2 — `backend/security/rate_limit_guard.py` + `backend/main.py` + `backend/app/llm_cascade.py`

- **Stav zapojení (grep):** `listen_provider_breaker_updates` ani `persist_shared_breaker_state` nemají žádná volání v `backend/main.py` ani `backend/app/llm_cascade.py` -> poctivě označeny jako **`IMPLEMENTED_UNWIRED`**.
- **Ochrana proti double-NOTIFY:** `alembic/versions/0006_rate_limit_and_breaker.py:190-194` a `backend/db/init.sql:613-630` už definují trigger `trg_provider_breaker_notify`. Do `persist_shared_breaker_state` (`rate_limit_guard.py:611,636`) přidán výchozí parametr `emit_explicit_notify: bool = False`.
- **ABA/ownership oprava `HALF_OPEN` v `backend/app/llm_cascade.py`:**
  - `DEFAULT_CASCADE_DEADLINE_SECONDS = 45.0` (`:40`) vs nový `half_open_probe_timeout_seconds = 60.0` (`:86`, striktně větší než per-cascade deadline!).
  - Přidán `_half_open_probe_token: Optional[str]`, `try_acquire_request() -> tuple[bool, Optional[str]]` s `uuid.uuid4().hex` a `release_probe_lock(probe_token)` uvolňující zámek výhradně při shodě tokenu (`:158-167`).
  - Všechna 4 uvolňovací místa (`:1143`, `:1163`, `:1204-1207`, `:1308-1315`) předávají konkrétní `provider_probe_token` / `model_probe_token`.
- **Logika `provider_summary["retry_scope"]` (`backend/app/llm_cascade.py:1438-1459`):**
  ```python
        effective_retry_scope = (
            "BURST" if (had_rate_limit or (skipped_open_breakers and min_retry_after is not None)) else None
        )
        provider_summary = {
            ...
            "retry_after_seconds": retry_after_final,
            "retry_scope": effective_retry_scope,
        }
  ```
  Pozn.: Při smíšeném selhání (`429 BURST` + `503`) `llm_cascade.py` správně vrací `BURST` a `retry_after_final = float(int(max(5, round(min_retry_after or 15))))`. `DAILY_QUOTA` z `llm_cascade.py` přímo neemitujeme (tu vynucuje `rate_limit_guard.py`).

### Bod 3 — `HttpResponseTelemetry.kt` + `OmnisCircuitBreaker.kt` + `OmnisApiGatewayClient.kt`

- **`HttpResponseTelemetry.kt:100-128` (doslovně):**
  - Při `retryScope == null`, `httpCode == 429` a `rawDeltaSec = 3600`: řádky `:115-119` zalogují varování `"HTTP 429 Retry-After=3600s without X-Omnis-Retry-Scope header; fail-safe clamped to BURST max 300s."` a řádek `:120` vrátí `rawDeltaSec.coerceIn(5L, 300L)` = `300L`.
  - Důvod: bez explicitní hlavičky `X-Omnis-Retry-Scope: DAILY_QUOTA` nelze odlišit chybný proxy header od skutečné denní kvóty (ochrana proti nechtěnému 24h zamknutí klienta).
- **`OmnisCircuitBreaker.kt:438-470` (doslovně):**
  - `reportFailure` přijímá `retryScope = httpTelemetry.retryScope` (`:438`), vypočítá `maxBound = maxRetryAfterForScope(retryScope)` (`:466`: `86_400L` pro `DAILY_QUOTA`, jinak `300L`) a ořeže `retryAfterSeconds?.coerceIn(MIN_RETRY_AFTER_SEC, maxBound)` (`:467`). Scope tedy nepřepisuje nekonzistentně.
- **`OmnisApiGatewayClient.kt:232-298`:**
  - **(a) Horní limit opakování:** `MAX_SHAPE_RESNAPSHOT_RETRIES = 2` (celkem max 3 volání s backoffy `250L`, `500L` ms). Ověřeno novým testem `repeated HTTP 409 409 409 stops after bounded retries with backoff and no infinite loop PASSED`.
  - **(b) Serverem smazané záznamy při `offset = -1`:** `pullElectricSyncDeltas` dnes počítá delty, ale neaplikuje lokální `delete` diffy do Room `messages` (poctivě označeno jako pending před release); `PENDING` položky v `omnis_sync_outbox` zůstávají nedotčené (ověřeno Robolectric testem).
  - **(c) Perzistence `lastShapeHandle`:** aktuálně pouze in-memory `@Volatile` (po pádu procesu se bezpečně začíná čerstvým `offset = -1`).

### Bod 4 — `reencrypt_secret_vault_v2.py` + `0007_dual_space_hybrid_rag.py` + `init.sql` + `verify_cutover.sh`

- **`scripts/reencrypt_secret_vault_v2.py:53-60,90-149`:**
  - Porovnává dekódované **32B KEK bajty** (`new_kek_bytes == legacy_derived_kek_bytes`) místo raw řetězců.
  - Na PostgreSQL používá `create_maintenance_async_engine` (bez 30s `command_timeout`) a před `stmt.with_for_update()` nastaví `SET LOCAL lock_timeout = '5s'`.
  - **Opravená chyba nalezená novým unit testem:** při předchozím odsazení byla `for entry in entries:` a `if apply_changes:` posunuta o 4 mezery (hrozil předčasný `commit()` po 1. řádku před kontrolou 2. poškozeného řádku). Nyní celý cyklus i jediný atomický `commit()`/`rollback()` běží uvnitř `async with session_factory() as session:`.
  - Nový test `tests/test_reencrypt_secret_vault_v2.py`: **3/3 PASSED** (`test_dry_run_and_v2_idempotency`, `test_rejects_equal_decoded_kek_bytes_with_different_encodings`, `test_rollback_on_corrupted_v1_row_in_apply_mode`).
- **Doslovná funkce `public.omnis_unaccent_simple(text)` (potvrzeno `IMMUTABLE`):**
  - `alembic/versions/0007_dual_space_hybrid_rag.py:34-43`:
    ```sql
    CREATE OR REPLACE FUNCTION public.omnis_unaccent_simple(input_text text)
    RETURNS text
    LANGUAGE sql
    IMMUTABLE
    STRICT
    PARALLEL SAFE
    SET search_path = pg_catalog, public
    AS $$
        SELECT lower(public.unaccent('public.unaccent'::regdictionary, COALESCE(input_text, '')));
    $$;
    ```
  - `backend/db/init.sql:644-653`: identická definice včetně `IMMUTABLE`, `STRICT`, `PARALLEL SAFE`, `SET search_path = pg_catalog, public`.
- **`scripts/verify_cutover.sh:56-59`:** zapojen krok `python3 scripts/verify_hnsw_explain.py --print-validity-sql` (`pg_index.indisvalid = true`) a explicitní plán sjednocení `rag_memory_64d` vs `vector_memories` přes samostatnou expand-and-contract migraci po ověření PG17 produkčních dat.

### Bod 5 — `AkgeTensorKernel.kt` + UI texty + `verify_ssot_manifest.py` + `DEPLOYMENT_FREE_NON_GCP.md`

- **`AkgeTensorKernel.kt:176-181` (doslovně):**
  ```kotlin
        val safeEntropy = if (entropy.isFinite() && entropy >= 0.0f) entropy else Float.POSITIVE_INFINITY
        val normalizedEntropy = if (safeEntropy.isFinite()) {
            sanitizeUnitFloat(safeEntropy / SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS, default = 1.0f)
        } else {
            1.0f
        }
  ```
  Surová diagnostická hodnota `entropy` není v `AkgeTensorKernel.kt:412` ořezávána na `2.08f` (ořez platí jen na normalizovaný `[0, 1]` poměr pro `selfHealing`/`anomaly`); `classifyEntropyStatus` (`:418-420`) blokuje vše `>= 2.08f`.
- **UI texty opraveny:**
  - `BadgeUnlockedHudNotification.kt:176`: `"COMMITMENT HASH [HMAC-SHA256 AUDIT]:"` -> `"LOKÁLNÍ OTISK [SHA-256 ODZNAK]:"`.
  - `BadgeTriggerManager.kt:88-90`: `"Vygenerování kryptografického ZK auditu..."` / `"ZERO-KNOWLEDGE-AUDIT"` -> `"Ověření lokálního auditního odznaku..."` / `"LOCAL-BADGE"`.
- **`scripts/verify_ssot_manifest.py:288-308`:** rozšířeno o `DOCUMENTATION.md`, zákaz `0001 -> 0004` / `0001 → 0004` v celém těle `README.md`, `AkgeTensorKernel.kt:104` a `backend/app/llm_cascade.py:2`.
- **`DEPLOYMENT_FREE_NON_GCP.md:1-3,354`:** přidán viditelný banner `DEPRECATED_HISTORICAL_DOC_V4_5` s odkazem na `v4.6.0-GA` SSOT a opravena nebezpečná poznámka o `--workers 1 --threads 4`.

---

## 3. Kompletní výsledky regrese (Bod 6)

| Příkaz | Výsledek | Přesné detaily |
| :--- | :--- | :--- |
| `python3 -m unittest ... (11 modulů)` | **OK (exit 0)** | `Ran 78 tests in 0.109s — OK (skipped=24)` (vč. `test_reencrypt_secret_vault_v2` 3/3 a opraveného `test_phase5_chaos_and_cutover`). |
| `python3 -m py_compile $(find backend scripts alembic tests -name "*.py")` | **OK (exit 0)** | `PY_COMPILE_OK` |
| `bash -n scripts/*.sh` | **OK (exit 0)** | `BASH_SYNTAX_OK` |
| `bash scripts/verify_and_clean_legacy.sh --verify-only` | **PASS (exit 0)** | Parita PG17/ElectricSQL/Room v19 + 0 legacy reziduí. |
| `bash scripts/pre_deletion_gate.sh` | **PASS (exit 0)** | Gate 1, 2 (7/7 SHA-256), 3A (`17/17`), 4 PASS; Gate 3B `SKIP` (bez `fastapi`/`sqlalchemy`/`aiosqlite`). |
| `python3 scripts/verify_ssot_manifest.py` | **PASS (exit 0)** | `v4.6.0-GA`, `models=4, routes=26, 0 drift issues`. |
| `python3 scripts/verify_hnsw_explain.py --self-test` | **PASS (exit 0)** | `good p95=11.4ms < 25.0ms; bad caught=3 errors; indisvalid SQL OK`. |
| `./gradlew :app:testDebugUnitTest --tests "com.example.gateway.HttpResponseTelemetryParserTest" --tests "com.example.data.sync.OmnisApiGatewayClientResnapshotTest" --no-daemon` | **BUILD SUCCESSFUL (exit 0)** | `7/7 PASSED` (4× `HttpResponseTelemetryParserTest` + 3× `OmnisApiGatewayClientResnapshotTest` vč. `409 -> 409 -> 409`). První spuštění skončilo HTTP 504 timeoutem proxy; opakovaný běh dokončen čistě. |
| `ruff` | **NOT_INSTALLED_IN_SANDBOX** | — |
| `bandit` | **NOT_INSTALLED_IN_SANDBOX** | — |
| `radon` | **NOT_INSTALLED_IN_SANDBOX** | — |
| `detekt` | **NOT_INSTALLED_IN_SANDBOX** | — |
| `pytest` | **NOT_INSTALLED_IN_SANDBOX** | Nahrazeno `python3 -m unittest`. |
| `psql` (PG17) | **NOT_INSTALLED_IN_SANDBOX** | Live migrace `0001..0007`, HNSW `EXPLAIN` a `LISTEN/NOTIFY` vyžadují CI/staging PG17. |

---

## 4. Validní JSON manifest

```json
{
  "audit_run": "002",
  "report_file": "audit_exports/002_20261225-2152_fix-round3-locks-listen-reg.md",
  "previous_report": "001_20261225-2030_fix-round2-pool-router-retry.md",
  "timestamp_utc": "2026-12-25T21:52:03Z",
  "target_version": "v4.6.0-GA",
  "android_version_code": 450,
  "release_recommendation": "BLOCK_RELEASE",
  "bugs_caught_and_fixed_in_round3": [
    "backend/database.py: excluded 30s asyncpg command_timeout from Alembic/maintenance, added tcp_keepalives_* server_settings, added RESET idle_session_timeout in finally",
    "backend/app/llm_cascade.py: raised HALF_OPEN probe timeout 45s -> 60s (> 45s deadline) and added uuid probe_token ownership check against ABA race",
    "backend/security/rate_limit_guard.py: default emit_explicit_notify=False to prevent double NOTIFY with 0006 DB trigger; documented IMPLEMENTED_UNWIRED",
    "scripts/reencrypt_secret_vault_v2.py: compared decoded 32B KEK bytes, added SET LOCAL lock_timeout='5s', fixed loop/commit indentation preventing partial commit on corrupt v1 row",
    "app/src/main/java/com/example/ui/*: replaced misleading HMAC-SHA256/ZK audit badge labels with honest local SHA-256 badge fingerprint text",
    "DEPLOYMENT_FREE_NON_GCP.md: added DEPRECATED_HISTORICAL_DOC_V4_5 banner and corrected --workers 1 --threads 4 note",
    "scripts/verify_ssot_manifest.py: extended drift checks to DOCUMENTATION.md, README.md body (forbid 0001 -> 0004), AkgeTensorKernel.kt, and llm_cascade.py"
  ],
  "regression": {
    "python_unittest_total": 78,
    "python_unittest_passed": 54,
    "python_unittest_failed": 0,
    "python_unittest_skipped": 24,
    "robolectric_targeted_passed": 7,
    "robolectric_targeted_failed": 0,
    "pre_deletion_gate": "PASS (Gate 3B SKIP)",
    "verify_ssot_manifest": "PASS (0 drift issues)",
    "verify_hnsw_explain_self_test": "PASS",
    "verify_and_clean_legacy": "PASS"
  },
  "not_installed_in_sandbox": ["ruff", "bandit", "radon", "detekt", "pytest", "psql"],
  "open_blockers_for_release": [
    "Run full Python integration suite (Gate 3B + 24 skipped tests) with fastapi/sqlalchemy/pydantic/cryptography in CI",
    "Execute Alembic 0001..0007, verify_hnsw_explain.py (indisvalid=true), and LISTEN/NOTIFY on live PostgreSQL 17",
    "Wire or explicitly defer listen_provider_breaker_updates / persist_shared_breaker_state and ElectricSQL delete-sync + handle persistence"
  ]
}
```
