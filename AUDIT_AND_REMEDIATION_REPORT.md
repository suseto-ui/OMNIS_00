# O.M.N.I.S. APEX v4.5.0-GA — Souhrnná zpráva z forenzního auditu a náprav (`REMEDIATION REPORT`)

Tento dokument shrnuje všechny ověřené nálezy, odstraněnou architektonickou kontaminaci a provedené opravy v repozitáři **`suseto-ui/OMNIS_00`** vedoucí ke sjednocení projektu na kanonickou produkční architekturu **O.M.N.I.S. APEX v4.5.0-GA**.

---

## 1. Cílová kanonická architektura (`v4.5.0-GA`)

- **Android klient (`app/`):** Kotlin 2.0, Jetpack Compose Material 3, striktně online-only **Zero-Secret** tenký klient (`applicationId = com.aistudio.omnis.app.bnndfx`, `versionCode = 450`, `versionName = "4.5.0"`). Lokální šifrovaná perzistence běží na **Room v19** (`omnis_encrypted_db`, SQLCipher AES-256-CBC, klíč v Android Keystore) + `omnis_sync_outbox` + **ElectricSQL 1.8.1**. Navigace obsahuje přesně **26 tras `OmnisTab`** (`18` pro `STANDARD_USER`, `8` exkluzivních pro `ADMIN_OPERATOR`).
- **Backend (`backend/`):** Python 3.11 + FastAPI + Gunicorn (`UvicornWorker`, `--workers 1 --threads 4` dle `Dockerfile`), oddělené zdravotní sondy `/livez` a `/readyz`, reverzní proxy `Caddyfile`.
- **Databáze a Server Vault (`backend/db/init.sql`, `alembic/`):** PostgreSQL 17 s rozšířeními `pgvector` (**64D HNSW**, nikoli 768D), `Apache AGE` (`omnis_causal_graph`) a `pgcrypto`, řízený verzovanými migracemi `alembic/versions/0001_initial_schema.py` → `0002_schema_variable_parity.py`. Klíče poskytovatelů jsou uloženy výhradně obálkově šifrované v `secret_vault` (`VAULT_MASTER_KEY`), auditní zápisy směrují do append-only `public.zk_audit_ledger`.
- **AI kaskáda (Server Vault Proxy):** Výhradně 6 kanonických cloudových modelů přes backendové proxy endpointy (`/api/v1/inference/*`, `/api/v3/omnis/process`, `/api/omnis/synthesize-5phases`, `/api/process`): `gemini-3.5-flash`, `gemini-2.5-flash`, `gemini-flash-latest`, `gemini-3.1-pro-preview`, `llama-3.3-70b-versatile` (GroqCloud) a `openrouter/free` (OpenRouter). Při výpadku sítě nebo kaskády přechází klient do pohotovostního režimu jističe (`OmnisCircuitBreaker`, `[POHOTOVOSTNÍ REŽIM]`), bez lokální AI emulace.

---

## 2. Vyčištění architektonické kontaminace a osiřelých větví

Z repozitáře byly odstraněny cizorodé a nekompatibilní soubory pocházející ze starších či paralelních větví návrhu:

1. **Rozštěpený paralelní backend (`backend/app/{api,compute,db,orchestrator,plugins,retrieval,security}/`):**
   - Smazáno **25** osiřelých souborů (včetně zbytků `NetworkSecurityPlugin`, paralelních routerů a duplicitní 768D/SSE logiky).
   - Zachována výhradně kanonická čtveřice v `backend/app/`: `__init__.py`, `db_engine.py`, `llm_cascade.py`, `main.py`.
2. **Android Room v20 a nekanonické streamovací komponenty:**
   - Odstraněno schéma `app/schemas/com.example.data.OmnisDatabase/20.json` (Android zůstává sjednocen na **Room v19**).
   - Odstraněny soubory `app/src/main/java/com/example/data/local/SyncLayerEntities.kt`, `app/src/main/java/com/example/ui/execution/ExecutionTelemetryBar.kt` a `app/src/main/java/com/example/data/sync/ExecutionStreamClient.kt`.
   - V `app/src/main/java/com/example/data/OmnisBatchSyncWorker.kt` odstraněny osiřelé odkazy na `mutationsUploaderOverride`.
3. **Nekanonické Alembic migrace, benchmarky a experimentální vrstvy:**
   - Odstraněny `alembic/versions/20261213_01_split_sync_and_core_schemas.py` a `alembic/versions/20261213_02_core_gatekeeper_audit_immutable.py`.
   - Odstraněny `infra/electricsql/shapes.yaml`, `benchmarks/gold_dataset_50.json`, `benchmarks/run_benchmark.py`, `rust/omnis_tensor_core/Cargo.toml`, `rust/omnis_tensor_core/src/lib.rs` a složka `tools/gemma4/`.
4. **Ověření čistoty kódu:**
   - Globální kontrola celého produkčního stromu potvrdila nulový výskyt řetězců `ollama`, `host.docker.internal`, `11434`, `tensor-worker`, `768D` / `vector(768)`, `MIGRATION_19_20`, `sync_tasks`, `sync_verdicts`, `sync_pending_mutations`, `core_knowledge_chunks`, `ExecutionTelemetryBar`, `NetworkSecurityPlugin`, `gold_dataset_50`, `/api/v1/execute/stream`, `20261213_0`, `omnis_tensor_core`, `gemini-3.6-flash`, `gemini-3.8-flash`, `gemma4:e4b`, `qwen2.5-coder` a `qwen3.5` v produkčním kódu (jediné zbylé výskyty jsou negativní asserce v testech a historický záznam opravy `ERR-011` v `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/defect_registry.md`).

---

## 3. Opravy bezpečnosti, databáze, autentizace a konfigurace

- **PostgreSQL 17 & Docker (`backend/db/init.sql`, `docker-compose.yml`, `alembic/versions/`):**
  - Sjednoceno schéma v `backend/db/init.sql` (rozšíření `vector`, `age`, `pgcrypto`, všechny kanonické tabulky včetně `retraction_watch_blacklist`, `causal_nodes`, `causal_edges`, `secret_vault`, `runtime_config`, `model_registry`, `prompt_policies`, `zk_audit_ledger`, RLS politiky a publikace `electric_publication_default`).
  - `docker-compose.yml` opatřen `healthcheck` sondami, nastavením `-c max_slot_wal_keep_size=2GB` a připojením `backend/db/init.sql`.
  - Append-only ochrana `public.zk_audit_ledger` zajištěna triggery (`BEFORE UPDATE OR DELETE`, `BEFORE TRUNCATE`) a serializačním poradním zámkem `pg_advisory_xact_lock`.
- **Fail-Closed start, sondy a CORS (`backend/main.py`):**
  - V produkčním prostředí (`ENV=production`) zakázán tichý fallback na mock DB (nedostupnost DB vede k chybě HTTP 503).
  - Oddělené sondy `/livez` a `/readyz` (ověřující `SELECT 1` i stav inicializace Vaultu).
  - CORS uzavřen na explicitní `ALLOWED_ORIGINS` (`_startup_settings.allowed_origins_list()`) bez wildcard regexů a s `allow_credentials=False`.
- **Bezpečnostní modul a RBAC (`backend/security/`, `backend/auth_router.py`):**
  - `backend/security/__init__.py` přímo exportuje guardy bez `None` fallbacků.
  - `backend/security/gateway_guard.py` používá línou DB závislost `_get_db_dependency()`, čímž předchází cyklickým importům.
  - `backend/auth_router.py` vynucuje `asyncio.Lock` pro jednorázový `POST /api/auth/bootstrap-admin`, minimální délku hesla 12 znaků a `threading.Lock` v autentizačním rate limiteru.
- **Zero-Secret Android klient (`app/build.gradle.kts`, `OmnisGeminiClient.kt`):**
  - Odstraněna klientská API a synchronizační tajemství z `BuildConfig` i úložiště; `OmnisGeminiClient.KeyPool` aktivně maže historické sloty `custom_gemini_key_1..3` a přebírá konfiguraci přes `GET /api/v1/client-gate` a `GET /api/v1/config/bootstrap`.
- **Sjednocení Python závislostí (`requirements.txt` & `backend/requirements.txt`):**
  - Oba soubory jsou plně srovnány na identický 28položkový seznam produkčních závislostí bez dekomisionovaných balíčků (`google-cloud-firestore`, `firebase-admin`, `google-cloud-secret-manager`).

---

## 4. Matematické, algoritmické a stavové opravy

- **AKGE-8D harmonický průměr (`backend/omnis_pipeline.py`, `AkgeTensorKernel.kt`):**
  - Sjednocen clamped vážený harmonický průměr $H_w = 8 / \sum(1 / \max(s_d, 0.01)) - p_\sigma$ nad pevným pořadím 8 dimenzí `[SYS, ECON, PSYCH, ECO, LAW, SEC, PHYS, SOC]` včetně výpočtu 28 párových interakcí a ořezu výsledku do `[0.0, 1.0]`.
- **Brána Gatekeeper G1–G6 a Shannonova entropie (`backend/gateway/gatekeeper.py`, `GatekeeperG1G6.kt`, `backend/csr_graph.py`):**
  - Paritní implementace bran G1–G6 (ISO/IEC 42001, EU AI Act čl. 5, NIS2 čl. 21 + `SYS -> LAW`, NIST SP 800-207 s PII/KEY redakcí).
  - Brána G5 odmítá `NaN`, `+Inf`, `-Inf` a neplatné váhy před jakýmkoli clampováním.
  - Brána G6 ověřuje L2 normu (s odmítnutím nulového/nekonečného vektoru) a Shannonovu entropii konzistentně v přirozených logaritmech (`math.log` / `ln`, tj. v natech) vůči prahu `S >= 2.08` (kde `ln(8) ≈ 2.07944`).
- **Kryptografické ZK řetězení (`OmnisConfidenceGate`, `AkgeTensorKernel.kt`, `backend/security/zk_ledger_service.py`):**
  - Sjednocena deterministická UTF-8 serializace řetězce `OMNIS-ZK-PROOF||...` a SHA-256 hashování.
- **Kvóty, jistič a vláknová bezpečnost (`backend/security/rate_limit_guard.py`, `OmnisCircuitBreaker.kt`, `HttpResponseTelemetry.kt`):**
  - `RateLimitGuard` chráněn pomocí `threading.RLock()` pro bezpečný běh pod `--workers 1 --threads 4`.
  - `OmnisCircuitBreaker` implementuje výchozí `15 s` cooldown, parsování `Retry-After` (delta sekundy i HTTP-date v intervalu `[5, 300]` s) a atomický `HALF_OPEN` probe zámek přes `halfOpenProbeInFlight.compareAndSet(false, true)`.
- **Android UI & serializace (`app/src/main/java/com/example/ui/OmnisViewModel.kt`):**
  - Opravena chyba kompilace Kotlinu na řádku `1161` v `OmnisViewModel.onToggleGoalTask`: nejednoznačné `Json.encodeToString(updatedTasks)` nahrazeno explicitním serializátorem `kotlinx.serialization.builtins.ListSerializer(OmnisTask.serializer())`.
- **Hygiena skriptů a konců řádků (`scripts/*`, `clean_build_env.sh`):**
  - Všechny soubory v `scripts/` a `clean_build_env.sh` mají čisté UTF-8 kódování bez BOM a jednotné konce řádků `LF` (bez `CRLF`), `.sh` skripty mají nastavený spustitelný příznak `+x`.

---

## 5. Úpravy `_OMNIS_VAULT/`, CI/CD, dokumentace a testů

- **`_OMNIS_VAULT/` a integritní indexy:**
  - Obnoveny a synchronizovány všechny uzly (`01_*` až `04_*`), odstraněn odkaz na `Gemma 4 + ` z `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/impact_verifications.md` a přepočteny skutečné SHA-256 otisky v `_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json` a `_OMNIS_VAULT/00_OMNIS_MASTER_INDEX.md` (`IMP-001`: `21a68b0e734f52cdc712bc43a8f6754e3980f25a83b955ba6fa4933930df06ce`).
- **CI/CD (`.github/workflows/`):**
  - Workflow soubory konsolidovány na `.github/workflows/production-ci-cd.yml` a `.github/workflows/deploy.yml` s navázáním na `scripts/pre_deletion_gate.sh`.
- **Dokumentace (`README.md`, `DOCUMENTATION.md`, `DEPLOYMENT_FREE_NON_GCP.md`, `TEST_OPERATION_PROTOCOL.md`):**
  - Odstraněny zastaralé odkazy na lokální Ollama/`gemma4:e4b`/`GEMMA4_*` a srovnán popis na 6 kanonických cloudových modelů, PG17 Server Vault, ElectricSQL 1.8.1 a Room v19.
- **Testovací sady (`backend/tests/`, `tests/`, `app/src/test/`):**
  - Aktualizovány backendové testy (`test_phase3_4_hardening.py` včetně doplnění testovacích Vault klíčů před tripem jističe v `test_llm_cascade_falls_back_deterministically_when_all_breakers_open`, `test_vault_and_remote_config.py`, `test_vault_admin_and_remote_proxy.py`, `test_payload_limits_and_ratelimit.py`, `test_cognitive_cascade_sync_and_engines.py`).
  - Aktualizovány Android unit/Robolectric testy (`ProductionAuditHardeningTest.kt`, `DynamicRuntimeConfigManagerTest.kt`, `OmnisDatabaseMigrationTest.kt` sjednocen na migrace `12 -> 19`, `OmnisBatchSyncWorkerTest.kt` přepojen na `outboxDaoOverride`, `AkgeCsrAndResilienceTest.kt`, `HttpResponseTelemetryParserTest.kt` a `OmnisQueryOutputVerificationTest.kt` ověřující `[POHOTOVOSTNÍ REŽIM]` místo odstraněné lokální AI emulace).

---

## 6. Stav ověření (Evidence k datu vytvoření zprávy)

### Úspěšně ověřeno přímo v aktuálním prostředí
- **Android kompilace (`compile_applet`):** Úspěšná (`Build succeeded`).
- **Android unit a Robolectric testy (`./gradlew :app:testDebugUnitTest --no-daemon --offline`):** **269 / 269 testů** v **57 testovacích sadách** prošlo (`0` selhání, `0` chyb, `0` přeskočených).
- **Syntaxe Pythonu (`python3 -m py_compile`):** Prošla bez chyb pro všechny `.py` soubory v `backend/`, `scripts/`, `alembic/`, `tests/`.
- **Integritní brány (`scripts/pre_deletion_gate.sh` & `scripts/verify_and_clean_legacy.sh --verify-only`):** `STATUS: PASS (0 errors)` — všech 7 uzlů v `_OMNIS_VAULT/` existuje a jejich SHA-256 součty souhlasí; žádné zakázané legacy soubory neexistují.
- **Spustitelné backendové unittesty (`unittest`):** **23** čistě Python/SQLite testů (parita schémat, AKGE-8D, Gatekeeper G1–G6, kaskáda jističe, ZK ledger a SQLite kaskády) prošlo bez selhání.

### `UNVERIFIED_ENV` (vyžaduje cílové prostředí / CI)
- **13 backendových testů závislých na externích balíčcích a PostgreSQL 17:** V tomto izolovaném kontejnerovém shellu nejsou nainstalovány balíčky `fastapi`, `sqlalchemy`, `pydantic`, `python-jose`, `passlib` ani běžící PostgreSQL 17 (s `Apache AGE`, `pgvector`, `pgcrypto`). Pro jejich plné spuštění v CI nebo cílovém prostředí použijte:
  ```bash
  RUN_PG_INTEGRATION_TESTS=1 pytest backend/tests tests -v
  ```
