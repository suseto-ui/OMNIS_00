# O.M.N.I.S. APEX — Audit Export Round 3 / Final Sandbox Gate (`final-sandbox-gate`)

- **AUDIT_RUN:** `003`
- **TIMESTAMP_UTC:** `2026-12-25T22:00:13Z` (`20261225-2200`)
- **MODE:** `FINAL_SANDBOX_GATE`
- **PREVIOUS_REPORT:** `002_20261225-2152_fix-round3-locks-listen-reg.md`
- **RELEASE_RECOMMENDATION:** `BLOCK_RELEASE` (ekvivalent `NO-GO / HOLD`)
- **COUNTS:** `{"python_unittest_total": 78, "python_unittest_passed": 54, "python_unittest_failed": 0, "python_unittest_skipped": 24, "android_xml_files": 15, "android_tests": 74, "android_failures": 1, "android_errors": 0, "android_skipped": 1, "gate3a_passed": 17, "ssot_drift_issues": 0}`
- **INSPECTED_FILES:** `docker-compose.yml`, `.env.example`, `backend/database.py`, `alembic/env.py`, `alembic/versions/0007_dual_space_hybrid_rag.py`, `scripts/verify_cutover.sh`, `backend/auth_router.py`, `backend/main.py`, `backend/routers/omnis_v3.py`, `backend/remote_config_router.py`, `backend/security/rate_limit_guard.py`, `backend/app/llm_cascade.py`, `scripts/reencrypt_secret_vault_v2.py`, `tests/test_reencrypt_secret_vault_v2.py`, `RELEASE_CHECKLIST_V4_5_0.md`, `.github/workflows/deploy.yml`, `app/src/test/java/com/example/Phase1To3HardeningTest.kt`
- **MISSING_FILES:** `["live PostgreSQL 17 / ElectricSQL 1.8.1 runtime evidence (psql not installed in sandbox)", "CI full-stack Python integration logs (fastapi, sqlalchemy, pydantic, cryptography, python-jose, passlib)", "git history (.git directory absent in sandbox)"]`

---

## 1. Tabulka invariantů `INV-01` .. `INV-12`

| ID | Invariant | Stav | Důkaz (`soubor:řádek` / test) |
| :--- | :--- | :--- | :--- |
| `INV-01` | Verzování `v4.5.1-GA` -> `v4.6.0-GA` (Android `versionCode = 450`) | `PASS` | `scripts/verify_ssot_manifest.py` (`0 drift issues`), `AkgeTensorKernel.kt:104`, `llm_cascade.py:2` |
| `INV-02` | Kanonický katalog 4 cloudových modelů bez `gemma4`/`ollama` v aktivním kódu | `PASS` | `verify_ssot_manifest.py` (`models=4`), `pre_deletion_gate.sh` PASS |
| `INV-03` | Dual-scope `Retry-After` + hlavička `X-Omnis-Retry-Scope` na všech HTTP `429` | `PASS` | `auth_router.py:151,161,658,801`, `main.py:872-873,975`, `omnis_v3.py:400`, `remote_config_router.py:396`, `rate_limit_guard.py:921..1484` |
| `INV-04` | 8 ortogonálních os & `H_w` (`w_min = 0.04`), `S < 2.08` | `PASS` | `AkgeTensorKernel.kt:112-117,176-181,412-420` |
| `INV-05` | Zero-Secret klient, `secret_vault` AES-256-GCM + `--dry-run` bez zámků | `PARTIAL` | `reencrypt_secret_vault_v2.py:90-98,144-148`, `test_reencrypt_secret_vault_v2` 3/3 PASS; živý PG17 + `cryptography` běh pending v CI |
| `INV-06` | `OMNIS-ZK-PROOF||` poctivě označen jako hash-chain / lokální badge otisk | `PASS` | `BadgeUnlockedHudNotification.kt:176`, `BadgeTriggerManager.kt:88-90` |
| `INV-07` | Transakční Alembic DDL bez 30s `command_timeout`, `INVALID` index cleanup | `PASS` | `backend/database.py:213-217,483-566`, `alembic/env.py:109-127` |
| `INV-08` | `HALF_OPEN` `probe_token` ABA fix, `time.monotonic()`, guard proti přepisu `DAILY_QUOTA` | `PASS` | `backend/app/llm_cascade.py:40,86,88,125-178,1466-1470` |
| `INV-09` | ElectricSQL pool = `10` + `30s` keepalive, `verify_cutover.sh` fail-closed přes `psql` | `PARTIAL` | `docker-compose.yml:72-73,112`, `.env.example:38-39`, `verify_cutover.sh:56-72`; `rate_limit_guard.py` stále `IMPLEMENTED_UNWIRED` |
| `INV-10` | ElectricSQL `HTTP 409` bounded retry; `lastShapeHandle` perzistence + `delete` diffy | `PARTIAL` | `OPEN_DEFERRED_TO_POST_SYNC_PR` (bounded `409 -> 409 -> 409` hotovo; perzistence `lastShapeHandle` a `delete` diffy odloženy) |
| `INV-11` | Historické dokumenty `v4.5.0-GA` označeny + Caddy TLS/HSTS + `/v1/shape` v `deploy.yml` | `PASS` | `DEPLOYMENT_FREE_NON_GCP.md:1-3`, `RELEASE_CHECKLIST_V4_5_0.md:1-3`, `.github/workflows/deploy.yml:232-243` |
| `INV-12` | Široká regrese v sandboxu (plné `:app:testDebugUnitTest` + 78 Python unittest) | `PARTIAL` | Python `78 (54 OK / 0 FAIL / 24 SKIP)`; Android `74 (72 OK / 1 FAIL / 1 SKIP)` — pre-existing drift v `Phase1To3HardeningTest.kt:133` |

---

## 2. Doslovné citace a nálezy (Body 1–5)

### Bod 1 — `docker-compose.yml` & `.env.example` (ElectricSQL pool limit)

`docker-compose.yml:71-73`:
```yaml
      ELECTRIC_MANUAL_TABLE_PUBLISHING: ${ELECTRIC_MANUAL_TABLE_PUBLISHING:-false}
      ELECTRIC_DB_POOL_SIZE: "${ELECTRIC_DB_POOL_SIZE:-10}"
      ELECTRIC_DATABASE_TCP_KEEPALIVE_IDLE: "30s"
```
`.env.example:37-39`:
```dotenv
ELECTRIC_MANUAL_TABLE_PUBLISHING=false
ELECTRIC_DB_POOL_SIZE=10
ELECTRIC_DATABASE_TCP_KEEPALIVE_IDLE=30s
```

Aktualizovaná tabulka rozpočtu spojení vůči PG17 `max_connections=100`:

| Složka | Vzorec | Max spojení |
| :--- | :--- | ---: |
| API Primary Pool (`--workers 4`) | `4 * (DB_POOL_SIZE=3 + DB_MAX_OVERFLOW=2)` | 20 |
| API Audit Pool (`--workers 4`) | `4 * (AUDIT_DB_POOL_SIZE=1 + AUDIT_DB_MAX_OVERFLOW=1)` | 8 |
| ElectricSQL 1.8.1 | `ELECTRIC_DB_POOL_SIZE=10` | 10 |
| Dedikované `LISTEN` / admin / lock | `omnis_graph_invalidated` (4) + rezerva | 4–8 |
| **Celkem (rezerva pod PG17 `max_connections=100`)** | **~42–46** | **< 100 (rezerva > 50)** |

### Bod 2 — `backend/database.py` + `alembic/env.py` + `0007_dual_space_hybrid_rag.py` + `scripts/verify_cutover.sh`

- **`alembic/env.py:109-127` (doslovně — bez 30s `command_timeout`, transakční `begin_transaction()`):**
  ```python
      with context.begin_transaction():
          context.run_migrations()

  async def run_async_migrations() -> None:
      configuration = config.get_section(config.config_ini_section, {})
      configuration["sqlalchemy.url"] = _resolve_sqlalchemy_url()

      connectable = async_engine_from_config(
          configuration,
          prefix="sqlalchemy.",
          poolclass=pool.NullPool,
      )
      async with connectable.connect() as connection:
          await connection.run_sync(do_run_migrations)
      await connectable.dispose()
  ```
- **`backend/database.py:483-536` (opraveno):**
  - Migrace `0001..0007` běží transakčně přes `async with target_engine.begin() as conn:` s `migration_engine=maint_engine` (**bez 30s `command_timeout`**).
  - Před každým `CREATE INDEX CONCURRENTLY IF NOT EXISTS` na `AUTOCOMMIT` `lock_conn` běží `_drop_invalid_index_if_present(lock_conn, idx_name)` (dotaz na `pg_index.indisvalid = false` a `DROP INDEX CONCURRENTLY IF EXISTS`).
- **Vyjasnění `0007_dual_space_hybrid_rag.py:101-121`:**
  - `0007` používá běžný `CREATE INDEX IF NOT EXISTS` (NIKOLI `CONCURRENTLY`) uvnitř standardní Alembic transakce (`alembic/env.py:109`):
    - `ix_{table_name}_hnsw_v2` (`USING hnsw (embedding_v2 halfvec_cosine_ops) WITH (m = 16, ef_construction = 64)`)
    - `ix_{table_name}_content_tsv_gin` (`USING gin (content_tsv)`)
    - `ix_{table_name}_age_node_code` (B-tree `(age_node_code)`)
- **`scripts/verify_cutover.sh:56-72` (fail-closed přes `psql`):**
  - Selže s `exit 1`, pokud chybí `psql`, chybí `DATABASE_URL` nebo jakýkoliv HNSW/GIN index vrátí `NOT indisvalid OR NOT indisready`.

### Bod 3 — `X-Omnis-Retry-Scope` a `time.monotonic()`

Všechna místa nastavující `X-Omnis-Retry-Scope` při HTTP `429`:
- `backend/security/rate_limit_guard.py:921,940` (`"BURST"`), `:971,987,1003` (`"DAILY_QUOTA"`), `:1119,1132` (`"BURST"`), `:1145,1156,1167,1484` (`"DAILY_QUOTA"`).
- `backend/routers/omnis_v3.py:398-400` (`headers["Retry-After"]` + `headers["X-Omnis-Retry-Scope"]`).
- `backend/remote_config_router.py:394-396` (`headers["Retry-After"]` + `headers["X-Omnis-Retry-Scope"]`).
- `backend/main.py:870-873` (OPRAVENO: přidáno předání `"X-Omnis-Retry-Scope"` z `persistent_headers`) a `:970-975`.
- `backend/auth_router.py:151,161,658,801` (OPRAVENO: přidáno `"X-Omnis-Retry-Scope": "BURST"` ke všem 4 HTTP `429` odpovědím, které dosud vracely jen `Retry-After`).
- `backend/app/llm_cascade.py:88`: `clock: Callable[[], float] = time.monotonic` -> `half_open_probe_started_at` používá **`time.monotonic()`** (odolné proti NTP skokům).
- `backend/app/llm_cascade.py:1466-1470`: přidán explicitní `GUARD` komentář proti přepsání `DAILY_QUOTA` z DB `provider_breaker_state` na `BURST`.

### Bod 4 — `scripts/reencrypt_secret_vault_v2.py:90-98,144-148`

```python
        async with session_factory() as session:
            stmt = select(SecretVaultEntry)
            if apply_changes:
                if maint_engine is not None:
                    await session.execute(text("SET LOCAL lock_timeout = '5s'"))
                stmt = stmt.with_for_update()
            res = await session.execute(stmt)
            entries = list(res.scalars().all())
            stats["total"] = len(entries)
```
V režimu `--dry-run` (`apply_changes=False`) se nevolá `SET LOCAL lock_timeout`, ani `with_for_update()`, ani `commit()`. Nově explicitně ověřeno v `tests/test_reencrypt_secret_vault_v2.py:154`.

### Bod 5 — `OmnisApiGatewayClient.kt` + `RELEASE_CHECKLIST_V4_5_0.md` + `.github/workflows/deploy.yml`

- `OmnisApiGatewayClient.kt`: `INV-10` zůstává **`PARTIAL`**; perzistence `lastShapeHandle` a aplikace serverem smazaných `delete` diffů (bez mazání `PENDING` položek `omnis_sync_outbox`) jsou v manifestu označeny jako **`OPEN_DEFERRED_TO_POST_SYNC_PR`**.
- `RELEASE_CHECKLIST_V4_5_0.md:1-3`: přidán banner `DEPRECATED_HISTORICAL_DOC_V4_5` s odkazem na `v4.6.0-GA` SSOT.
- `.github/workflows/deploy.yml:232-243`: po lokální kontrole `http://127.0.0.1:8000/readyz` následuje veřejná HTTPS kontrola přes Caddyfile (`curl -sSI "${PUBLIC_URL}/readyz"` s povinnou hlavičkou `Strict-Transport-Security` + kontrola cesty `/v1/shape?table=messages&offset=-1`).

---

## 3. Výsledky testů v sandboxu (Bod 6)

| Příkaz | Výsledek | Přesný počet / Poznámka |
| :--- | :--- | :--- |
| `./gradlew :app:testDebugUnitTest --no-daemon` | **FAILED (exit 1)** | XML souhrn (`15` souborů): **`tests=74, failures=1, errors=0, skipped=1`**.<br>Jediné selhání (pre-existing): `com.example.Phase1To3HardeningTest.hybridInferenceOrchestrator_respectsHardwareRamGateAnd1500msTimeout` (`Phase1To3HardeningTest.kt:133`) — `AssertionError: expected:<CLOUD_DELEGATED> but was:<OFFLINE_FALLBACK>`.<br>Přeskočeno: `GeminiApiKeyDiagnosticsTest.testValidateBuildConfigKeyFormat_validStandardKeyGivesOk`. |
| `python3 -m unittest ... (11 modulů)` | **OK (exit 0)** | `Ran 78 tests in 0.114s — OK (skipped=24)` (vč. rozšířeného `test_reencrypt_secret_vault_v2`). |
| `bash scripts/pre_deletion_gate.sh` | **PASS (exit 0)** | Gate 1, 2 (7/7 SHA-256), 3A (`17/17`), 4 PASS; Gate 3B `SKIP`. |
| `python3 scripts/verify_ssot_manifest.py` | **PASS (exit 0)** | `v4.6.0-GA` (`models=4, routes=26, 0 drift issues`). |
| `python3 scripts/verify_hnsw_explain.py --self-test` | **PASS (exit 0)** | `good p95=11.4ms < 25.0ms; bad caught=3 errors; indisvalid SQL OK`. |
| `python3 -m py_compile` + `bash -n scripts/verify_cutover.sh` | **PASS (exit 0)** | `SYNTAX_OK`. |
| `ruff` / `bandit` / `radon` / `detekt` / `pytest` / `psql` | **NOT_INSTALLED_IN_SANDBOX** | Běží v GitHub Actions CI / PG17 stagingu. |

---

## 4. Validní JSON manifest

```json
{
  "audit_run": "003",
  "report_file": "audit_exports/003_20261225-2200_final-sandbox-gate.md",
  "previous_report": "002_20261225-2152_fix-round3-locks-listen-reg.md",
  "timestamp_utc": "2026-12-25T22:00:13Z",
  "target_version": "v4.6.0-GA",
  "android_version_code": 450,
  "release_recommendation": "BLOCK_RELEASE",
  "connection_budget_pg17_max_100": {
    "api_primary_4_workers": 20,
    "api_audit_4_workers": 8,
    "electric_db_pool_size": 10,
    "listen_and_admin_reserve": "4-8",
    "estimated_total_max": "42-46"
  },
  "deferred_items": {
    "INV-10": "OPEN_DEFERRED_TO_POST_SYNC_PR (lastShapeHandle persistence + server-side delete diffs without touching PENDING omnis_sync_outbox)",
    "rate_limit_guard_shared_breaker_listener": "IMPLEMENTED_UNWIRED (emit_explicit_notify=False; DAILY_QUOTA guard comment added to llm_cascade.py)"
  },
  "sandbox_test_results": {
    "android_full_suite": {
      "xml_files": 15,
      "tests": 74,
      "failures": 1,
      "errors": 0,
      "skipped": 1,
      "failed_test": "com.example.Phase1To3HardeningTest.hybridInferenceOrchestrator_respectsHardwareRamGateAnd1500msTimeout (expected:<CLOUD_DELEGATED> but was:<OFFLINE_FALLBACK> at line 133)",
      "skipped_test": "com.example.api.GeminiApiKeyDiagnosticsTest.testValidateBuildConfigKeyFormat_validStandardKeyGivesOk"
    },
    "python_unittest": {
      "tests": 78,
      "passed": 54,
      "failed": 0,
      "skipped": 24
    },
    "pre_deletion_gate": "PASS (Gate 3B SKIP)",
    "verify_ssot_manifest": "PASS (0 drift issues)",
    "verify_hnsw_explain_self_test": "PASS"
  },
  "not_installed_in_sandbox": ["ruff", "bandit", "radon", "detekt", "pytest", "psql"]
}
```
