# OMNIS by Suseto (O.M.N.I.S. APEX v4.6.0-GA)

**OMNIS by Suseto** (**O.M.N.I.S. APEX** — Autonomous Polymathic Execution & Invariant Engine) je transdisciplinární kognitivní architektura a exekuční platforma pro Android (Kotlin 2.0 & Jetpack Compose Material 3, **striktně online-only Zero-Secret klient**) integrovaná se sjednoceným open-source Python FastAPI backendem, **PostgreSQL 17** (`pgvector` 64D HNSW + `Apache AGE` kauzální graf + `secret_vault` AES-256-GCM), lokální cache **Room v19 SQLCipher** (`AES-256-CBC`), **ElectricSQL 1.8.1** synchronizací a striktním Zero-Fluff výstupním validátorem.

---

## 🏗️ 1. Celková architektura systému a End-to-End zpracování výstupů

```mermaid
graph TD
    GATE[Pre-Auth Gate: GET /api/v1/client-gate] --> AUTH[JWT / Google Sign-In + GET /api/v1/config/bootstrap]
    AUTH --> UI[Jetpack Compose M3 UI / 26 OmnisTab tras]
    UI -->|UDF StateFlow| VM[OmnisViewModel & Anti-Spam]
    VM -->|1. Preflight & Sanitizace| GW[OmnisPromptGateway & OmnisPromptSanitizer]
    GW -->|2. Dual-Gate Input & 64D RAG| G_IN[Gatekeeper G1-G6 + Room v19 SQLCipher Cache]
    G_IN -->|3. Zero-Secret Server Proxy| API["FastAPI Proxy -> PostgreSQL 17 Server Vault (AES-GCM) -> LLM Cascade"]
    API -->|4. 5-Fázový cyklus & AKGE-8D| AKGE[Harmonický průměr H_w 8D + Autokorekční smyčka σ]
    AKGE -->|5. Dual-Gate Output & RBAC Redakce| VAL[Gatekeeper G1-G6 + UnifiedResponseEvaluator + ZK SHA-256]
    VAL -->|6. Transakční Outbox| DB[Room v19 SQLCipher -> ElectricSQL 1.8.1 / PostgreSQL 17]
```

### Klíčové průchody dat a výstupů (Zero-Secret & Strict Online-Only)
1. **Předautentizační brána a hydratace konfigurace:** Ještě před přihlášením klient ověří veřejnou bránu `GET /api/v1/client-gate` (`min_supported_version_code = 450`, `online_only = true`, režim údržby, uvítací přehled `OmnisIntroPreviewScreen`). Po přihlášení (`POST /api/auth/login`, `/api/auth/register` nebo Google Sign-In `/api/auth/google`) služba `DynamicRuntimeConfigManager` hydratuje z `GET /api/v1/config/bootstrap` dynamickou mapu endpointů, modely (`model_registry`), systémové prompty/persony (`prompt_policies`), feature flagy a kvóty rolí.
2. **Zero-Secret tenký klient (Android):** V APK (`BuildConfig`, `SharedPreferences`, `OmnisSecureStorage`) nejsou uloženy žádné API ani synchronizační klíče — `OmnisGeminiClient.KeyPool` při startu proaktivně vymaže případné historické sloty `custom_gemini_key_1..3`, `network_security_config.xml` (`usesCleartextTraffic="false"`) i `OmnisBackendConfig.requireSecureBackendUrl` vynucují HTTPS a veškeré volání AI, Vision OCR i extrakce dokumentů směrují výhradně přes autentizované backendové proxy endpointy. `OmnisViewModel.sendQuery` ověří limity vstupu, volitelný `OmnisPromptGateway` (v režimu `EXPERT`), uloží záznam do šifrované databáze **Room v19** (`omnis_encrypted_db`) + `omnis_sync_outbox` a předá dotaz `OmnisGeminiClient.synthesize`. Ten aplikuje sanitizaci (`OmnisPromptSanitizer`), `OmnisSemanticCache` a `RefusalLadderEngine`, poté volá proxy `/api/v1/inference/cascade` nebo `/api/v3/omnis/process`, přes `HttpResponseTelemetryParser` zachovává reálný stav `HTTP 429`, dual-scope `Retry-After` (`BURST: [5, 300]` s pro provider backoff, `DAILY_QUOTA: [5, 86400]` s do UTC půlnoci, výchozí `15` s) i `X-RateLimit-*` / `X-Omnis-Retry-Scope` hlavičky a řídí jediný sdílený 1s odpočet s atomickým `HALF_OPEN` probe zámkem v `OmnisCircuitBreaker` (`ReadinessProbeRepository` souběžně ověřuje `GET /readyz`). Při výpadku spojení nebo kaskády přejde rozhraní do **pohotovostního režimu jističe** bez falešné lokální AI emulace.
3. **Validace, 8D harmonizace a výstup:** Vygenerovaný text projde autokorekční smyčkou `TensorMonitorService`, výpočtem 8D harmonického průměru $H_w = 8 / \sum (1 / \max(s_d, 0.01)) - p_{\sigma}$ (`AkgeTensorKernel`), kanonickým kryptografickým ZK potvrzením (`OMNIS-ZK-PROOF||<prev_hash>||<query_hash>||<r:.4f>||<tier>||<nonce>[||OVERRIDE_ACTIVE]`, 1:1 parita s `ZkAuditLedgerService` a PostgreSQL 17 triggerem) a RBAC filtrací v `UnifiedResponseEvaluator`.
4. **Backendový průchod, Fail-Closed Runtime & Server Vault (FastAPI + PostgreSQL 17):** V `ENV=production` aplikace při startu deterministicky `await`-uje ověření PostgreSQL (`SELECT 1`), verzované migrace **Alembic** (`0001_initial_schema` → `0002_schema_variable_parity` → `0003_vault_telemetry_and_slot_aliases` → `0004_iam_users_sessions_quotas` → `0005_orthogonal_8d_weights_and_deep_dive`, s automatickým rozšířením `alembic_version.version_num` na `VARCHAR(64)`) a dešifrování serverového trezoru ještě před `yield` (bez tichého mock fallbacku); zdraví reportují oddělené sondy `/livez` a `/readyz`. Middleware `enforce_https_in_production` (v produkci bez `"testclient"` ve výjimce loopback) a `add_owasp_security_headers` vynucují HTTPS/TLS, OWASP hlavičky i `Cache-Control: no-store` na auth/admin/user trasách, zatímco **`Strict-Transport-Security` (HSTS) nastavuje výhradně `Caddyfile`** (`M-12`; `Caddyfile` zároveň směruje `/v1/shape*` na `electric:3000` s `flush_interval -1`); `build_pg_ssl_context()` zakazuje `CERT_NONE` v produkci a je používán i pro Apache AGE `asyncpg.connect`. Všechny AI klíče jsou obálkově šifrovány v tabulce `secret_vault` pomocí `VAULT_MASTER_KEY` a spravovány za běhu z Admin Hubu (`/api/v1/admin/vault/keys*`) bez rekompilace APK; `/download/apk` vyžaduje autentizaci a v produkci blokuje `app-debug.apk`. Inference proxy endpointy (`/api/omnis/synthesize-5phases`, `/api/process`, `/api/v3/omnis/process`, `/api/v1/inference/{cascade,vision-ocr,document-extract,dialectic,compare,summarize}`) běží v jedno-workerové topologii Gunicorn (`--workers 1 --threads 4`), směrují telemetrii do sjednoceného `backend/dev.py` (`token_telemetry_service`) a vynucují `GatekeeperG1G6`, přímou autentizační závislost `verify_omnis_auth`, ochranu `rate_limit_guard.py`, `ConsequenceRiskAnalyzer`, Shannonovu entropii $S < 2.08$ a append-only zápis do `public.zk_audit_ledger`.

---

## 🌟 2. 8D Funkční Matice a Dual-Gate Gatekeeper G1–G6

Každý kognitivní podnět i výstup je deterministicky hodnocen napříč 8 fundamentálními doménami $\vec{V} = [\text{SYS}, \text{ECON}, \text{PSYCH}, \text{ECO}, \text{LAW}, \text{SEC}, \text{PHYS}, \text{SOC}]$ (28 párových interakcí) za použití **harmonického průměru**, takže kritické selhání jediné domény (např. `LAW = 0.08`) není zamaskováno vysokým skóre ostatních dimenzí.

Před vstupem do 8D Matice dopadů i před předáním výstupu uživateli (**Dual-Gate**) procházejí data sekvenční vrstvou **`Gatekeeper G1–G6`** (`GatekeeperG1G6.kt` / `backend/gateway/gatekeeper.py`), která při selhání (`NaN`/`Inf`, nulový vektor, prompt injection, zakázané praktiky EU AI Act Art. 5 nebo překročení entropie $S \ge 2.08$) přeruší zpracování výjimkou **`GatekeeperChainException`**:

1. **G1 (`ISO/IEC 42001 Sec. 8.2`):** Epistemická sanitizace a blokace prompt injection / úniku systémových direktiv.
2. **G2 (`EU AI Act — nařízení (EU) 2024/1689`):** Zákaz zakázaných praktik (čl. 5), povinnosti transparence (čl. 50) a minimální sémantická hustota.
3. **G3 (`NIS2 čl. 21` & národní zákon o kybernetické bezpečnosti):** Prevence kybernetických vektorů a kontrola kauzální cesty `SYS -> LAW`.
4. **G4 (`NIST SP 800-207` + `GDPR čl. 5, 25, 32`):** Ochrana Zero-Trust autorizace a redakce PII/tajemství (`[REDACTED_PII]`, `[REDACTED_KEY]`, včetně nových prefixů `AQ.`).
5. **G5 (`AKGE-8D Invariant`):** Kontrola konečnosti (`NaN`/`Inf`), ortogonální systémové pnutí $\sigma \in [0,0; 0,85)$ (nižší = stabilnější) vs. koherence $C \in [0,0; 1,0]$ (vyšší = lepší) a normalizace vah.
6. **G6 (`L2 & Shannon S < 2,08`):** L2 vektorová integrita, bifurkační práh Shannonovy entropie ($S < 1,90$ `NOMINAL`, $1,90 \le S < 2,08$ `WARNING — blízkost bifurkace`, $S \ge 2,08$ `BLOCKED`) a dynamická Eulerova charakteristika $\chi = \beta_0 - \beta_1 + \beta_2$.

---

## 👥 3. Uživatelské role (RBAC), Navigační panel a Mapa 26 tras (`OmnisTab`)

Aplikace dělí 26 navigačních tras definovaných v `OmnisTab` (`app/src/main/java/com/example/ui/OmnisNavigationState.kt`, popisky v `OmnisStrings.kt`) do **4 přesných sekcí** striktně podle role:
- **`STANDARD_USER` (`UserTabRouter` / `UserDrawerContent` — 18 přístupných obrazovek ve 3 sekcích):**
  - **Hlavní moduly (5):** `Kokpit` (`DASHBOARD`), `Kognitivní Chat` (`CHAT`), `Kauzální Simulátor` (`CAUSAL_SIMULATOR`), `Dialektická Aréna` (`DIALECTICS`), `8D Oktagon` (`ANALYTICS`).
  - **Kognitivní systémy (4):** `Nexus Topologie` (`NEXUS`), `Multi-Agent Debata` (`MULTI_AGENT_DEBATE`), `Plánovač Scénářů` (`SCENARIOS`), `Tenzorový Dohled & ZK` (`TENSOR_OVERSIGHT`).
  - **Pracovní prostor (9):** `Cíle & Mise` (`GOALS`), `Artefakty` (`ARTIFACTS`), `Sémantická Paměť` (`MEMORY`), `Synchronizační Fronta` (`SYNC_LOGS`), `Jádro & Telemetrie` (`CORE_TELEMETRY`), `Metodika` (`GUIDE`), `Reputace & Odznaky` (`REPUTATION`), `Profil Operátora` (`PROFILE`), `Nastavení` (`SETTINGS`).
- **`ADMIN_OPERATOR` (`AdminTabRouter` / `AdminDrawerContent` — všech 26 obrazovek ve 4 sekcích):** Navíc zpřístupňuje 8 operátorských pohledů v sekci **Administrace**: `Admin Hub` (`ADMIN`, vč. `AdminDbHealthCard` a Server Vault konzole), `Matice Dopadů` (`MATRIX`), `Kognitivní Uzly` (`NODES`), `Systémová Telemetrie` (`TELEMETRY`), `Sémantická Váha Lab` (`TEST_SEMANTIC`), `Prompt & Forenzní Lab` (`DEV_PROMPT_LAB`), `Produkční Audit` (`PRODUCTION_AUDIT`) a `APEX Telemetrie` (`APEX_DASHBOARD`).
- **Mimotabové prvky panelu a `Kokpit`:** Hlavička zobrazuje `OMNIS by Suseto`, reálnou identitu přihlášené session, roli (`ADMIN` / `USER`) a tlačítko zavření `×` (`48.dp`). Sekce `Konverzační vlákna` pracuje nad skutečnými vlákny z Room v19 (`+ Nové`, přepínání, přejmenování, mazání přes potvrzovací `AlertDialog`). Přepínač `Switch to User` / `Switch to Admin` je čistě klientský náhled dostupný výhradně pro serverově ověřenou roli `ADMIN_OPERATOR`. Obrazovka `Kokpit` (`DASHBOARD`) nabízí `+ Nové vlákno`, odkaz `Dialektická aréna`, KPI `H_w composite` a `28-párová provázanost` (z `AkgeTensorKernel` / `AkgeAutonomousStabilizer`), `Synchronizace Outbox` s reálným počtem `pending`, 3 rychlé čipy (`Analyzovat 8D matici`, `Syntéza priorit cílů`, `Bezpečnostní prověrka NIS2`) a dolní odkazy (`Navrhnout řešení`, `Všechny cíle`, `Galerie artefaktů`).

Pokus o přepnutí na admin trasu z role `STANDARD_USER` je blokován na klientu v `OmnisViewModel.setTab` i na serveru přes `verify_omnis_auth`. Podrobný popis všech 26 tras, datových toků, Server Vaultu a stavů banneru `ChatStatusBanner` obsahuje **`DOCUMENTATION.md`**.

---

## 🔄 4. Sjednocené CI/CD Pipelines (GitHub Actions)

Duplicitní workflow soubory byly konsolidovány do **2 autoritativních pipelines**:

| Workflow | Účel | Klíčové brány a výstupy |
| :--- | :--- | :--- |
| **`.github/workflows/production-ci-cd.yml`** | Primární QA, bezpečnost a CI release | Python 3.11 (`py_compile` nad `backend scripts alembic tests`, `ruff check backend/ scripts/ tests/`, `bandit -ll`, `radon cc --max B`, `pre_deletion_gate.sh`, `verify_and_clean_legacy.sh --verify-only`, `pytest backend/ tests/ --cov-branch >= 80 %`), Detekt + `:app:testDebugUnitTest`, R8 APK/AAB s povinným podpisem na release větvích/tazích (`exit 1` bez keystore; mimo release `UNSIGNED_DEBUG_ONLY` / `UNSIGNED-DEBUG-`, `SIGNING_STATUS.txt` + `SHA256SUMS.txt`), volitelný SonarCloud (`SONAR_TOKEN`), `.github/dependabot.yml`. |
| **`.github/workflows/deploy.yml`** | Tag release & deterministický OCI VM deploy | Validuje `pre_deletion_gate.sh`, `verify_and_clean_legacy.sh --verify-only`, `:app:testDebugUnitTest`, vynucuje podepsaný release keystore (nepodepsaný build povolen pouze ručně přes `allow_unsigned_debug=true` s prefixem `UNSIGNED-DEBUG-` bez publikace Release), publikuje podepsaný GitHub Release pro tagy `v*.*.*` a deterministicky nasazuje přesný `TARGET_SHA` přes SSH na OCI VM s ověřením HTTP 200 `/readyz` a automatickým rollbackem. |

---

## 🚀 5. Příkazy pro sestavení, testování a idempotentní OCI provoz

```bash
# 1. Kontrola syntaxe backendu, migrací, testů a Vault/Schema/Legacy parity bran
python3 -m py_compile $(find backend scripts alembic tests -name "*.py")
./scripts/pre_deletion_gate.sh
./scripts/verify_and_clean_legacy.sh --verify-only

# 2. Plný backend & bezpečnostní Quality Gate (vyžaduje závislosti z backend/requirements.txt + pytest/ruff)
ruff check backend/ scripts/ tests/
PYTHONPATH=. pytest backend/ tests/ --cov=backend --cov-branch --cov-report=xml:coverage.xml --cov-fail-under=80
python3 scripts/verify_quality_gate.py --coverage-xml coverage.xml

# 3. Android Unit & Robolectric testy + lokální Release APK/AAB
gradle :app:testDebugUnitTest --no-daemon
./scripts/release_v4_5_0.sh

# 4. Idempotentní aktualizace a nasazení na OCI Always Free VM (PostgreSQL 17 + Server Vault + Caddy)
# Z Windows PowerShellu:
pwsh -File scripts/deploy_oci_ps.ps1
# Přímo na OCI serveru / z Linuxu:
./scripts/deploy_oracle_cloud.sh
./scripts/verify_cutover.sh
```

Podrobný návod krok za krokem pro OCI, DuckDNS, PostgreSQL 17 a Server Vault najdete v **`DEPLOYMENT_FREE_NON_GCP.md`**, provozní protokol testovacího provozu a Go/No-Go kritéria v **`TEST_OPERATION_PROTOCOL.md`**.

---

## 📦 6. Poznámky k vydání `v4.5.1-GA` (a základu `v4.5.0-GA`)

- **SSOT sjednocení (`v4.5.1-GA`) — Stav kaskády, tenzorová polarita a topologické invarianty:** Oddělen stav infrastruktury (`infraReadiness` z `GET /readyz`) od stavu kaskádového jističe (`CircuitBreakerState = { CLOSED, HALF_OPEN, OPEN }`) a lokální sliding-window proxy kvóty (`LocalQuotaStatus`); selhaná kaskáda zobrazuje detailní `tierAttempts` a `SOP` bez falešného zeleného štítku `READY`. Odstraněn trojitý rozpor polarity mezi `stressTensorSigma` ($\sigma < 0,85$, nižší = stabilnější) a `coherenceScore` ($C \in [0,0; 1,0]$, vyšší = lepší), opraven dynamický výpočet Eulerovy charakteristiky $\chi = \beta_0 - \beta_1 + \beta_2$ (pro $\beta_0=1, \beta_1=5, \beta_2=0$ platí $\chi = -4$) a trojstavová bifurkace Shannonovy entropie `S` (`NOMINAL` / `WARNING` / `BLOCKED`).
- **Právní přesnost a izolace domén:** Spotřebitelské šablony a karta `§ 2161 odst. 5 OZ` (roční vyvratitelná domněnka vady včetně zákonné výjimky) se vykreslují výhradně pro `DomainContext.CONSUMER_LEGAL` s uživatelem zadanou částkou; v technických relacích jsou skryty. `Sémantická brána` odděluje `detectedDomain` od `suggestedDomain`, nabízí renderovaný přepínač `Náhled / Zdroj`, strukturovaná editovatelná pole, ukotvenou akční lištu a tlačítko `×`.
- **Server Vault, živá verifikace modelů a účtování:** `model_registry` živě ověřuje kanonický katalog **4 cloudových modelů** dle SSOT manifestu `backend/config/omnis_manifest.json` (`eco` = `gemini-3.5-flash-lite`, `pro` = `gemini-3.8-flash` s dvojnásobnou sazbou `$1.50/$7.50` za 1M tokenů od `1.1.2027`, cached `$0.15`, `llama-3.3-70b-versatile`, `openrouter/free`; lokální `gemma4:e4b`/`gemma4_local`/Ollama, tier `edge` i deprecovaný `gemini-2.5-flash` byly odstraněny) a `VaultSnapshot.activeAdminModelId` sjednocuje všechny 4 pohledy v Admin Hubu. Validace Gemini klíčů podporuje i moderní prefixy (`AQ.`), směruje testy přes nativní `x-goog-api-key` na `generativelanguage.googleapis.com` a sjednocuje enumeraci `VaultProvider = { GEMINI, GROQ, OPENROUTER, SYNC }`. Explicitně odděleno šifrování **Klient Room DB (`SQLCipher 4.9.0 / 16 KB page size AES-256-CBC`)** vs **Server Vault (`AES-256-GCM / VAULT_MASTER_KEY`)** i nákladové pole (`BillingTier`, `Odhadovaná hodnota tokenů`, `Skutečně účtováno`, baseline Eco a zdroj/datum kurzu USD/CZK).
- **Material 3 responzivita (`320.dp`–`412.dp`, `fontScale` až `1,5f`) & `PanelUiState<T>`:** Sjednocen `TopAppBar`, všechny hlavičky karet převedeny na `FlowRow`/`LazyRow`, podzáložky a filtry vybaveny počítadly, minimální dotykové cíle zvýšeny na `48.dp`, destruktivní akce odděleny pod potvrzovací `AlertDialog`, analytické panely vybaveny 4stavovým kontraktem `PanelUiState<T>` (`Loading`/`Data`/`Empty`/`Error`) a `JVM Heap Telemetrie` pozastavuje vzorkování mimo aktivní lifecycle (`collectAsStateWithLifecycle`).
- **Zero-Secret Thin Client & Server Vault:** Klientské API a synchronizační klíče byly z APK kompletně odstraněny (`BuildConfig` ani úložiště telefonu neobsahují žádná tajemství). Veškeré klíče poskytovatelů (`secret_vault`), modely (`model_registry`), systémové prompty (`prompt_policies`) a feature flagy (`runtime_config`) jsou centrálně šifrovány v PostgreSQL 17 pomocí `VAULT_MASTER_KEY` a řízeny ze serveru přes `/api/v1/client-gate`, `/api/v1/config/bootstrap`, `/api/v1/inference/*` a `/api/v1/admin/*`.
- **Produkční Hardening (`[FIX-01]`–`[FIX-12]` & `[ROLE-01]`–`[ROLE-06]`):** Zrušen tichý DB mock fallback v `ENV=production` (`DatabaseUnavailableError` -> HTTP 503, včetně `knowledge_synthesis.py` a `zk_ledger_service.py`), opravena Apache AGE `ag_catalog` oprávnění v `backend/db/init.sql`, nasazeny verzované migrace `Alembic` (`0001_initial_schema.py`, `0002_schema_variable_parity.py`), zaveden deterministický `await` start DB/migrací/Vaultu před `yield` a oddělené sondy `/livez` a `/readyz`. CORS omezen na explicitní `ALLOWED_ORIGINS` bez wildcard regexů a s `allow_credentials=False`; odstraněn hardcoded root admin e-mail ve prospěch jednorázového `POST /api/auth/bootstrap-admin` (min. 12 znaků hesla, fail-closed SHA-256 strategie v `auth_strategy.py`). Doplněno vynucení HTTPS (`enforce_https_in_production`), OWASP bezpečnostní hlavičky v `main.py` i `Caddyfile`, JWT `iat`/`jti`/`iss`/`token_type`, auth brute-force rate limiter (`15`/60 s), WebSocket ověření aktivního uživatele a auditní testy `backend/tests/test_security_and_db_audit.py` a `ProductionAuditHardeningTest.kt`.
- **Gateway Guard, LLM/OCR Guardrails & Nové Testy:** Odstraněn záložní `None` fallback v `backend/security/__init__.py` a kruhový import DB v `backend/security/gateway_guard.py` přes línou závislost `_get_db_dependency()`. Modul `backend/security/rate_limit_guard.py` (provozovaný v jedno-workerovém režimu bez Redis/DB perzistence kvót) chrání `/api/v1/inference/cascade`, `vision-ocr` a `document-extract` před Base64 bombami, podvrženým MIME a vyčerpáním kvót a na všech denních `HTTP 429` odpovědích vystavuje `X-RateLimit-Limit`, `X-RateLimit-Remaining: 0` a dynamický `Retry-After` do UTC půlnoci (`1..86400` s); sady `tests/` a `backend/tests/` pokrývají fail-fast DB, CORS, auth bootstrap, paritu schématu (`test_schema_variable_parity.py`), OWASP hlavičky, WebSocket auth a limity payloadů.
- **Parita Android telemetrie a UX (`HTTP 429` + `/readyz`):** Přidán parser `HttpResponseTelemetryParser` (`HttpResponseTelemetry.kt`), sdílený 1s ticker jističe (`failureThreshold = 2`, `cooldown = 15 s` sjednocený se serverovým `ProviderCircuitBreaker`) s atomickým `HALF_OPEN` probe zámkem a potvrzeným `ADMIN_OPERATOR` override (`OmnisCircuitBreaker.kt`, `ResilienceManager.kt`), foreground sonda `ReadinessProbeRepository` (`GET /readyz` s `404 -> /healthz` fallbackem označeným jako neověřený), odolnost outbox/sync vrstev proti přechodnému `429`/`503` (`OmnisSyncRepository.kt`, `OmnisApiGatewayClient.kt`) a rolemi oddělené UI v `ChatStatusBanner`, `SyncStatusComponent`, `AdminDbHealthCard` (`min 48.dp` dotykové cíle v `DbHealthSection.kt`) a `CoreTelemetryHubView` — vše ověřeno Robolectric testy (`HttpResponseTelemetryParserTest`, `OmnisCircuitBreakerTelemetryTest`, `ReadinessProbeRepositoryTest`, `ChatStatusBannerTest`, `ProductionAuditHardeningTest`).
- **Opravy logiky a výstupní syntézy:** Sjednocena formule harmonického průměru 8D v `backend/omnis_pipeline.py`, sjednoceny 4 kanonické cloudové modely (`DEFAULT_MODELS` / `UNIFIED_FALLBACK_MODELS`: `gemini-3.5-flash-lite`, `gemini-3.8-flash`, `llama-3.3-70b-versatile`, `openrouter/free`), opravena serializace dataclass/Pydantic modelů v `engine.py` a `engine_router.py`, opraveno chybějící `await` u 5fázové orchestrace a sjednocen `OmnisCircuitBreaker` + `ChatStatusBanner`.
- **Idempotentní OCI Update & DB zálohování:** `scripts/deploy_oci_ps.ps1`, `scripts/deploy_oracle_cloud.sh` a `scripts/verify_cutover.sh` automaticky zálohují PostgreSQL 17 před migrací, zachovávají stávající `VAULT_MASTER_KEY` a klíče v `secret_vault`, ověřují paritu před/po aktualizaci a testují živé sondy `/livez`, `/readyz` a inference endpointy podle `TEST_OPERATION_PROTOCOL.md`.
- **Topologická mapa & `_OMNIS_VAULT/`:** Všechny indexované artefakty ve Vaultu, `00_TOPOLOGY_GRAPH.json` a `00_OMNIS_MASTER_INDEX.md` jsou srovnány na verzi `v4.5.0-GA` (Room `v19`, 26 `OmnisTab` tras, aktuální SHA-256 otisky ověřované přes `pre_deletion_gate.sh`).
- **Android Production Release:** `versionCode = 450`, `versionName = "4.5.0"`, R8 minifikace a shrink resources (`proguard-rules.pro`), povinný podpis přes `OMNIS_KEYSTORE_BASE64` na release tazích/větvích (`v*.*.*`, `release/*`).
- **Parita menu, doplnění souborů a defenzivní ošetření (`M-01`–`M-09`):** Sjednoceny české i anglické popisky všech 26 tras a 4 sekcí draweru (`OmnisStrings.kt`), klientský RBAC náhled `Switch to User` / `Switch to Admin`, potvrzovací dialog mazání vláken, skutečná data na obrazovce `Kokpit` (bez fallback čísel), `WorkManager` guard v `SyncStatusComponent.kt`, oddělené klikací plochy u řádků vláken a `verticalScroll` před `padding` v obou drawerech, doplněny soubory `alembic/script.py.mako`, `backend/db/__init__.py`, `tests/__init__.py`, `pyproject.toml`, `local.properties.example` a proměnné v `.env.example`, plus strukturované logování a `CancellationException`/`asyncio.CancelledError` hygiena v backendu i Kotlinu. Aktualizovány texty o aplikaci (`MethodologyView.kt`, `SettingsView.kt`, `OmnisLoginScreen.kt`, `intro_highlights` v `DynamicRuntimeConfigManager.kt` a `backend/vault_config_service.py`, `metadata.json`, `README.md`, `DOCUMENTATION.md`).
- **Aplikované P0 sjednocení (`M-01`–`M-12`, stav po schválení `SCHVÁLENO: Fáze P0`):**
  - **Alembic (`M-01`, `M-02`):** Odstraněn konfliktní `alembic/__init__.py` (stínící PyPI balíček `alembic` při `PYTHONPATH=.`) a do `alembic/env.py` doplněno automatické bezpečné rozšíření `public.alembic_version.version_num` na `VARCHAR(64)` pro 37znakovou revizi `0003_vault_telemetry_and_slot_aliases` (řetězec `0001` → `0004`).
  - **ZK Ledger RBAC & kanonický hash (`M-03`, `M-04`):** V `backend/db/init.sql` sjednocena append-only práva `omnis_app_rw` (`REVOKE UPDATE, DELETE, TRUNCATE`, `GRANT SELECT, INSERT` + sekvence `zk_audit_ledger_seq_id_seq`). Formule závazku sjednocena napříč `backend/schemas/akge.py`, `backend/csr_graph.py`, `backend/latent_causal_engine.py` a `AkgeTensorKernel.kt` na `OMNIS-ZK-PROOF||<prev_hash>||<query_hash>||<r:.4f>||<tier>||<nonce>[||OVERRIDE_ACTIVE]`.
  - **Fail-Closed produkce, Caddy & TLS (`M-05`, `M-07`, `M-08`, `M-09`):** V `ENV=production` odstraněny tiché mock fallbacky (`backend/database.py`, `multi_agent_orchestrator.py`, `domain_dictionaries.py`, `apex_orchestrator_engine.py`, `autopoiesis.py`). Do `Caddyfile` přidáno `reverse_proxy /v1/shape* electric:3000` (`flush_interval -1`). Endpoint `/download/apk` vyžaduje autentizaci a v produkci blokuje `app-debug.apk`. Sdílený helper `build_pg_ssl_context()` zakazuje `DB_SSL_ALLOW_SELF_SIGNED` (`CERT_NONE`) v produkci a je použit i pro Apache AGE `asyncpg.connect`; `"testclient"` vyloučen z produkčního `_LOOPBACK_HOSTS`.
  - **Konsolidace routeru a Android parita (`M-06`, `M-10`, `M-11`, `M-12`):** `backend/dev_router.py` převeden na re-export shim do připojeného `backend/dev.py` (`token_telemetry_service`). V `UserAuthService.kt` a `OmnisGeminiClient.kt` sjednoceny reference na `com.example.data.DatabaseConfig.isTesting`. Limit `MAX_RETRY_AFTER_SEC` v `HttpResponseTelemetry.kt` a `OmnisCircuitBreaker.kt` zvýšen z `300L` na `86_400L` s pro denní kvóty. Doplněn runtime flow pro `RECORD_AUDIO` v `SystemPermissionManager.kt`, `PermissionsOnboardingView.kt` (rationale dialog, přesměrování do nastavení aplikace, `48.dp` cíle) a `ContextCompat.checkSelfPermission` stráže v `SpeechToTextManager.kt` i `SpeechController.kt`.

### GitHub Actions Secrets & Supply-Chain Poznámka
- Backend & nasazení: `OMNIS_BACKEND_URL`, `OCI_VM_HOST`, `OCI_VM_USER`, `OCI_SSH_PRIVATE_KEY`, `SONAR_TOKEN`.
- Produkční podpis APK/AAB: `OMNIS_KEYSTORE_BASE64`, `OMNIS_KEYSTORE_PASSWORD`, `OMNIS_KEY_ALIAS`, `OMNIS_KEY_PASSWORD` (na release větvích a tazích je podpis povinný — při absenci pipeline selže `exit 1`; mimo release nebo při ručním `workflow_dispatch` s `allow_unsigned_debug=true` vznikají artefakty označené `UNSIGNED_DEBUG_ONLY` / `UNSIGNED-DEBUG-` bez publikace Release).
- Všechny GitHub Actions v `.github/workflows/*.yml` jsou připnuté k ověřeným 40znakým commit SHA a automatizované týdenní aktualizace spravuje `.github/dependabot.yml`.

---

## ✉️ Kontakt & Repozitář
* **GitHub Repository:** [https://github.com/suseto-ui/OMNIS_00](https://github.com/suseto-ui/OMNIS_00)
* **Email:** suseto.servis@gmail.com
