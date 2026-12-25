# OMNIS by Suseto – Kompletní operátorský, technický a architektonický manuál (v4.6.0-GA)

**OMNIS by Suseto (Autonomous Polymathic Execution & Invariant Engine — AKGE-8D)** je transdisciplinární kognitivní architektura pro Android (Kotlin 2.0 / Jetpack Compose Material 3, `versionCode = 450`, `versionName = "4.5.0"`, **striktně online-only Zero-Secret klient**) integrovaná s Python FastAPI backendem, **PostgreSQL 17** (`pgvector` dual-space `embedding_64d` + `embedding_v2 halfvec(768)` + `content_tsv` GIN, `Apache AGE` `omnis_causal_graph`, `secret_vault` AES-256-GCM), klientskou cache **Room v19 SQLCipher** (`AES-256-CBC`), **ElectricSQL 1.8.1** synchronizací a **8D tenzorovou logikou** s harmonickým vážením dopadů.

---

## 📖 ČÁST I: UŽIVATELSKÝ, RBAC A NAVIGAČNÍ SYSTÉM (26 TRAS)

### 1.1 Dvoudimenzionální řízení rozhraní (Dimenze A × Dimenze B)

```mermaid
quadrantChart
    title Dvoudimenzionální řízení rozhraní O.M.N.I.S.
    x-axis Kognitivní úroveň: BEGINNER --> EXPERT
    y-axis Bezpečnostní role: STANDARD_USER --> ADMIN_OPERATOR
    quadrant-1 Správce infrastruktury & Expert
    quadrant-2 Správce v přehledovém režimu
    quadrant-3 Běžný uživatel & Začátečník
    quadrant-4 Analytik s expertním pohledem
```

| Dimenze | Typ řízení | Hodnoty | Dopad na logiku a výstup |
| :--- | :--- | :--- | :--- |
| **Dimenze A** | **Bezpečnostní role (RBAC)** | `STANDARD_USER` vs `ADMIN_OPERATOR` | Řídí přístup k 18 uživatelským vs 26 celkovým obrazovkám, spouštění servisních akcí (včetně Server Vault konzole), kvóty v `runtime_config` a formátování odpovědi v `UnifiedResponseEvaluator`. |
| **Dimenze B** | **Kognitivní pokročilost** | `BEGINNER` vs `EXPERT` | Řídí zapnutí preflight `OmnisPromptGateway`, hustotu indikátorů v `ChatView`, úroveň vysvětlení a viditelnost diagnostických metrik. |

### 1.2 Kompletní mapa všech 26 navigačních tras (`OmnisTab`)

Veškeré trasy definuje `enum class OmnisTab` (`app/src/main/java/com/example/ui/OmnisNavigationState.kt`) s přesnými CS/EN názvy v `OmnisStrings.kt`. Přístup je hlídán na úrovni `OmnisViewModel.setTab` i oddělených routerů `UserTabRouter.kt` (18 povolených tras ve 3 sekcích) a `AdminTabRouter.kt` (všech 26 tras ve 4 sekcích).

| # | Sekce draweru | Přesný název (CS / EN) | `OmnisTab` ID | Role | Cílový Composable / modul | Primární funkce |
| :-: | :--- | :--- | :--- | :--- | :--- | :--- |
| 1 | Hlavní moduly | `Kokpit` / `Cockpit` | `DASHBOARD` | `STANDARD_USER`+ | `OmnisCockpitView` | `+ Nové vlákno`, `Dialektická aréna`, KPI `H_w composite`, 8D radar, `28-párová provázanost`, `Synchronizace Outbox`, 3 rychlé čipy a dolní odkazy |
| 2 | Hlavní moduly | `Kognitivní Chat` / `Cognitive Chat` | `CHAT` | `STANDARD_USER`+ | `ChatView` + `DomainDetailContent` | Hlavní kognitivní chat, `ChatStatusBanner`, hlas / Photo Picker / serverové OCR vstupy, SHA-256/HMAC auditní odznaky |
| 3 | Hlavní moduly | `Kauzální Simulátor` / `Causal Simulator` | `CAUSAL_SIMULATOR` | `STANDARD_USER`+ | `CausalSimulatorView` | Interaktivní kauzální simulátor dopadů `do(X)` nad bazálním záznamem |
| 4 | Hlavní moduly | `Dialektická Aréna` / `Dialectical Arena` | `DIALECTICS` | `STANDARD_USER`+ | `DialecticEngineView` | Dialektický engine (`/api/v1/inference/dialectic`) napojený do chatu |
| 5 | Hlavní moduly | `8D Oktagon` / `8D Octagon` | `ANALYTICS` | `STANDARD_USER`+ | `OctagonDashboard` | 8D Radarová diagnostika, simulace skóre, komparace a fixace domén |
| 6 | Kognitivní systémy | `Nexus Topologie` / `Nexus Topology` | `NEXUS` | `STANDARD_USER`+ | `NexusVisualizerView` / `NexusView` | Topologie agentní sítě a interaktivní multi-agentní spolupráce |
| 7 | Kognitivní systémy | `Multi-Agent Debata` / `Multi-Agent Debate` | `MULTI_AGENT_DEBATE` | `STANDARD_USER`+ | `MultiAgentDebateView` | Strukturovaná oponentní debata mezi specializovanými agenty |
| 8 | Kognitivní systémy | `Plánovač Scénářů` / `Scenario Planner` | `SCENARIOS` | `STANDARD_USER`+ | `ScenarioPlannerView` | Projekce strategických scénářů z posledního záznamu |
| 9 | Kognitivní systémy | `Tenzorový Dohled & ZK` / `Tensor Oversight & ZK` | `TENSOR_OVERSIGHT` | `STANDARD_USER`+ | `TensorOversightView` | Dohled nad tenzorovým pnutím $\sigma$, stabilitou výpočtu a append-only SHA-256/HMAC potvrzeními |
| 10 | Pracovní prostor | `Cíle & Mise` / `Goals & Missions` | `GOALS` | `STANDARD_USER`+ | `GoalTrackerView` | Správa cílů, milníků a kompenzačních úkolů |
| 11 | Pracovní prostor | `Artefakty` / `Artifacts` | `ARTIFACTS` | `STANDARD_USER`+ | `ArtifactGalleryView` | Galerie generovaných artefaktů s exportem a mazáním |
| 12 | Pracovní prostor | `Sémantická Paměť` / `Semantic Memory` | `MEMORY` | `STANDARD_USER`+ | `MemoryView` | Prohlížeč konsolidovaných paměťových fragmentů a sémantická injektáž |
| 13 | Pracovní prostor | `Synchronizační Fronta` / `Sync Queue` | `SYNC_LOGS` | `STANDARD_USER`+ | `SyncLogScreen` | Stav fronty `omnis_sync_outbox` do PostgreSQL 17 a `SyncLogManager` |
| 14 | Pracovní prostor | `Jádro & Telemetrie` / `Core & Telemetry` | `CORE_TELEMETRY` | `STANDARD_USER`+ | `CoreTelemetryHubView` | Hub jádrové telemetrie filtrovaný podle `UserRole` |
| 15 | Pracovní prostor | `Metodika` / `Methodology` | `GUIDE` | `STANDARD_USER`+ | `MethodologyView` | Metodika AKGE-8D, Server Vault architektura a průvodce používáním dle role |
| 16 | Pracovní prostor | `Reputace & Odznaky` / `Reputation & Badges` | `REPUTATION` | `STANDARD_USER`+ | `UserProgressDashboard` | Přehled pokroku, reputace a konzistence práce se systémem |
| 17 | Pracovní prostor | `Profil Operátora` / `Operator Profile` | `PROFILE` | `STANDARD_USER`+ | `ProfileScreen` | Profil uživatele, role, biometrický zámek a správa JWT relace |
| 18 | Pracovní prostor | `Nastavení` / `Settings` | `SETTINGS` | `STANDARD_USER`+ | `SettingsView` | Režim `BEGINNER`/`EXPERT`, preferovaný serverový model, TTS, jazyk, záloha JSON a info o verzi |
| 19 | Administrace | `Admin Hub` / `Admin Hub` | `ADMIN` | `ADMIN_OPERATOR` | `AdminHubView` (`AdminDbHealthCard`, `GeminiApiKeyDiagnosticCard`) | Diagnostika DB, schvalování uživatelů a **Server Vault & Remote Config konzole** (`secret_vault`, `model_registry`, `prompt_policies`) |
| 20 | Administrace | `Matice Dopadů` / `Impact Matrix` | `MATRIX` | `ADMIN_OPERATOR` | `OctagonDashboard` (Admin view) | Operátorský přímý vstup do 8D matice a korekčních akcí |
| 21 | Administrace | `Kognitivní Uzly` / `Cognitive Nodes` | `NODES` | `ADMIN_OPERATOR` | `CognitiveNodesView` | Správa naučených kognitivních uzlů a čištění synchronizovaných dat |
| 22 | Administrace | `Systémová Telemetrie` / `System Telemetry` | `TELEMETRY` | `ADMIN_OPERATOR` | `TelemetryDashboardView` | Nízkoúrovňové interní logy telemetrie a správa vyrovnávací paměti |
| 23 | Administrace | `Sémantická Váha Lab` / `Semantic Weight Lab` | `TEST_SEMANTIC` | `ADMIN_OPERATOR` | `TestSemanticChatView` | Laboratoř pro testování sémantických vah a re-syntéz |
| 24 | Administrace | `Prompt & Forenzní Lab` / `Prompt & Forensic Lab` | `DEV_PROMPT_LAB` | `ADMIN_OPERATOR` | `DevPromptLab` | Ladění prahů `OmnisPromptGateway`, živé testy serverové kaskády a diagnostika logů |
| 25 | Administrace | `Produkční Audit` / `Production Audit` | `PRODUCTION_AUDIT` | `ADMIN_OPERATOR` | `ProductionAuditView` | Produkční audit databáze, Zero-Secret politika a čištění starých záznamů (`daysOld = 14`) |
| 26 | Administrace | `APEX Telemetrie` / `APEX Telemetry` | `APEX_DASHBOARD` | `ADMIN_OPERATOR` | `ApexTelemetryDashboardView` | Agregovaná telemetrie APEX orchestrátoru a stability systému |

**Mimotabové prvky draweru (`UserDrawerContent` & `AdminDrawerContent`):**
- Hlavička panelu: `OMNIS by Suseto`, reálná identita přihlášeného účtu a aktivní role (`ADMIN` / `USER` / `USER*` v náhledu) ze skutečné session, zavření `×` (`48.dp`).
- Sekce `Konverzační vlákna`: skutečná vlákna z Room v19, tlačítko `+ Nové`, přepínání aktivního vlákna, přejmenování a mazání s potvrzovacím dialogem (`AlertDialog`). Klikací plocha řádku vlákna je oddělena od tlačítek `Edit`/`Delete`, `verticalScroll` je před `padding`.
- Patička: přepínač `Switch to User` / `Switch to Admin` (čistě klientský náhled dostupný výhradně pro serverově ověřenou roli `ADMIN_OPERATOR`; pro `STANDARD_USER` skrytý i blokovaný v `OmnisAuthService.setPreviewAsUser`) a tlačítko odhlášení (`48.dp`).

> **Poznámka k RBAC izolaci:** Pokus `STANDARD_USER` o navigaci na libovolnou z tras 19–26 je zachycen v `OmnisViewModel.setTab` i ve výchozí větvi `UserTabRouter` a bezpečně přesměrován zpět na `OmnisTab.CHAT`.

---

## ⚙️ ČÁST II: HLOUBKOVÉ PROVÁZÁNÍ LOGIKY A ZPRACOVÁNÍ VÝSTUPŮ (END-TO-END)

### 2.1 Klientská exekuční linka (Zero-Secret Thin Client + `DynamicRuntimeConfigManager`)

```mermaid
sequenceDiagram
    autonumber
    participant UI as Login / ChatView / Cockpit
    participant CFG as DynamicRuntimeConfigManager
    participant VM as OmnisViewModel
    participant GW as OmnisPromptGateway & Sanitizer
    participant DB as Room v19 (SQLCipher) + Outbox
    participant CLI as OmnisGeminiClient (Zero-Secret Proxy)
    participant MON as TensorMonitor + AkgeTensorKernel
    participant OUT as UnifiedResponseEvaluator + ZK

    UI->>CFG: GET /api/v1/client-gate (pre-auth min verze 450, údržba, intro)
    UI->>CFG: Auth JWT / Google -> GET /api/v1/config/bootstrap
    CFG-->>VM: Hydratace modelů, promptů, endpointů, kvót a preference
    UI->>VM: sendQuery(rawPrompt)
    VM->>VM: Anti-spam & Empty guard
    alt Režim EXPERT + Gateway ON
        VM->>GW: Preflight scoring (hrozby/hustota)
    end
    VM->>DB: Insert user OmnisRecord + omnis_sync_outbox
    VM->>CLI: synthesize(sanitizedPrompt, role, ecoMode)
    CLI->>CLI: OmnisPromptSanitizer + OmnisSemanticCache
    CLI->>CLI: Gatekeeper G1-G6 + 6-Gate RefusalLadder + Komprese f(σ)
    alt Online Backend Proxy dostupný
        CLI->>CLI: JWT Bearer -> /api/v1/inference/cascade nebo /api/v3/omnis/process
        Note right of CLI: Server Vault (secret_vault AES-GCM) + HttpResponseTelemetryParser (HTTP 429, Retry-After BURST [5..300s] / DAILY_QUOTA [5..86400s], X-RateLimit-*, X-Omnis-Retry-Scope)
    else Jistič OPEN nebo nedostupný backend
        CLI->>CLI: Pohotovostní režim jističe (OmnisCircuitBreaker Standby + 1s odpočet)
    end
    CLI-->>VM: Surový výstup + doménové vektory
    VM->>MON: shouldTriggerSelfHealing() -> max 1x autokorekční smyčka
    VM->>MON: AkgeTensorKernel.calculateWeightedHarmonicMean() (H_w)
    VM->>OUT: OmnisConfidenceGate.generateZkCommitment(OMNIS-ZK-PROOF)
    VM->>OUT: evaluateResponseForRole(STANDARD_USER vs ADMIN_OPERATOR)
    OUT->>DB: Insert assistant OmnisRecord + SHA-256/HMAC auditní otisk + Outbox
    DB-->>UI: StateFlow reaktivní vykreslení + ChatStatusBanner + ReadinessProbeRepository (/readyz)
```

#### Kritické mechanizmy na straně Androidu
1. **Zero-Secret architektura a správa klíčů (`OmnisGeminiClient.KeyPool` & `ProductionAuditManager`):**
   - Klientský APK soubor neobsahuje žádné API ani synchronizační klíče (`BuildConfig.GEMINI_API_KEY` a `OMNIS_SYNC_API_KEY` zůstávají prázdné). `OmnisGeminiClient.KeyPool.initFromContext` při startu proaktivně maže případná historická úložiště (`omnis_custom_keys_prefs`, `custom_gemini_key_1..3`).
   - Veškerá inference (text, Vision OCR `/api/v1/inference/vision-ocr`, extrakce dokumentů `/api/v1/inference/document-extract`, dialektika `/api/v1/inference/dialectic`, komparace `/api/v1/inference/compare`, sumarizace `/api/v1/inference/summarize`) je směrována přes JWT autentizované backendové proxy endpointy a `HttpResponseTelemetryParser` (`HttpResponseTelemetry.kt`). Ten zachovává reálný HTTP kód (včetně `429`), vynucuje dual-scope `Retry-After` podle hlavičky `X-Omnis-Retry-Scope` (`BURST` nebo neuvedeno -> `[5, 300]` s; `DAILY_QUOTA` -> `[5, 86400]` s do UTC půlnoci; chybějící/poškozená `429` hlavička -> výchozích `15` s), načítá `X-RateLimit-Limit` / `X-RateLimit-Remaining` (při absenci ponechává `null` bez syntézy falešných čísel) a rediguje citlivé tokeny v `serverDetail` (max 240 znaků). `OmnisCircuitBreaker` přijímá až `86_400L` s pro denní kvóty.
   - **Oprávnění & `DatabaseConfig` SSOT:** Všechna klientská volání testovacího režimu směřují na `com.example.data.DatabaseConfig.isTesting` (`UserAuthService.kt`, `OmnisGeminiClient.kt`). Runtime oprávnění `RECORD_AUDIO` je integrováno v `SystemPermissionManager.kt`, `PermissionsOnboardingView.kt` (rationale dialog, přesměrování do nastavení aplikace, dotykové cíle `min 48.dp`) a vynuceno před spuštěním rozpoznávání hlasu v `SpeechToTextManager.kt` i `SpeechController.kt`.
2. **Stav jističe, sdílený 1s odpočet, `/readyz` sonda a rolemi řízené UI (`ChatStatusBanner`, `SyncStatusComponent`, `AdminDbHealthCard`, `CoreTelemetryHubView`):**
   - Při `HTTP 429` (okamžitě) nebo po 2 selháních v řadě přepne `OmnisCircuitBreaker` do `OPEN` s absolutním termínem `cooldownExpiresAtMs` a jediným sdíleným 1s korutinovým tickerem. Po vypršení cooldownu přejde do `HALF_OPEN` a atomický zámek `tryAcquireRequestPermission()` propustí právě jeden testovací probe požadavek; během aktivního `429` cooldownu potlačuje `OmnisGeminiClient` duplicitní opakovací smyčky, legacy kaskádní fallbacky i Self-Refine.
   - Během aktivního `429` cooldownu je běžné tlačítko `Reset` neaktivní (`canManualReset() == false`); pouze `ADMIN_OPERATOR` má k dispozici potvrzovací dialog (`confirm_operator_override_button`) spouštějící auditovaný `operatorOverrideReset()` (bez klamavého tvrzení o obnově serverové kvóty).
   - `ReadinessProbeRepository` ve foreground životním cyklu `OmnisViewModel` periodicky sonduje `GET /readyz` (30s interval v klidu, 10s při `DEGRADED_503`/`UNREACHABLE`, ručně přes `48.dp` tlačítka `readiness_recheck_button` / `btn_test_cloudsql_conn`) bez zásahu do inferenčního jističe. Rozlišuje `READY`, `DEGRADED_503` (včetně `reasons`: `app_not_ready`, `vault_not_loaded`, `migrations_not_applied`, `database_query_failed`), `UNREACHABLE` a `UNKNOWN`; záložní `/healthz` volá výhradně při `HTTP 404` (`legacyHealthFallbackUsed = true`, podsystémy ponechány `null`).
   - `ChatStatusBanner` odděluje klidnou pilulku pro `STANDARD_USER` (`gemini_status_standard`, `rate_limit_cooldown_pill`) od expertní/operátorské telemetrické karty (`gemini_fallback_banner`, `rate_limit_quota_detail`, `readiness_status_badge`). Synchronizační vrstvy (`OmnisSyncRepository`, `OmnisApiGatewayClient`) při přechodném `429`/`503` ponechávají outbox položky `PENDING` a zastavují dávku při `429`; všechny interaktivní prvky v `DbHealthSection.kt` splňují minimální výšku `48.dp`.
3. **Dynamický katalog modelů (`model_registry` & `/api/v1/config/bootstrap`):**
   - Primární modely seedované a živě verifikované na serveru v `backend/vault_config_service.py` (`DEFAULT_MODELS`, sjednoceno s `DynamicRuntimeConfigManager.UNIFIED_FALLBACK_MODELS`, `OmnisGeminiClient.PRIMARY_TEXT_MODELS`, `rate_limit_guard.DEFAULT_MODEL_WHITELIST` a jednotným `VaultSnapshot.activeAdminModelId` — **4 kanonické cloudové modely**; lokální `gemma4:e4b`/`gemma4_local`/Ollama, tier `edge` i deprecovaný `gemini-2.5-flash` byly odstraněny — Vertex AI 20.10.2026 / AI Studio auto-route 1.12.2026):
     - `gemini-3.5-flash-lite` (`provider = gemini`, `tier = eco`, `is_default_eco = true`)
     - `gemini-3.8-flash` (`provider = gemini`, `tier = pro`, `is_default_pro = true`, role `AUDITOR` a `ADMIN_OPERATOR`; od `1.1.2027` dvojnásobná sazba `$1.50/$7.50` za 1M tokenů)
     - `llama-3.3-70b-versatile` (`provider = groq`, `tier = eco`)
     - `openrouter/free` (`provider = openrouter`, `tier = eco`)
   - Ceny, `BillingTier` (`FREE_TIER` vs. `PAID_TIER`), odhad tokenové hodnoty vs. reálně účtovaná částka a referenční kurz USD/CZK jsou mapovány v `GeminiModelPricing.kt` (konzervativní horní sazba pro `gemini-3.8-flash` `$1.50/$7.50`); konkrétní seznam dostupných modelů dodává server po přihlášení v `GET /api/v1/config/bootstrap`. Administrátor může zvolit konkrétní exekuční model i slot trezoru (`VaultSelectionMode = AUTO_ROTATION | MANUAL_OVERRIDE`, `VaultProvider = { GEMINI, GROQ, OPENROUTER, SYNC }`), přičemž testování Gemini klíčů probíhá nativně přes `generativelanguage.googleapis.com` (`x-goog-api-key`) s podporou klíčů `AQ.`.
4. **Konečná úprava výstupu (`UnifiedResponseEvaluator` + ZK):**
   - Před uložením a vykreslením projde odpověď bránou `GatekeeperG1G6`, vypočítá se vážený harmonický průměr 8D (`AkgeTensorKernel`) a podepíše se append-only SHA-256/HMAC hash-chain řetězcem `OMNIS-ZK-PROOF||...` (nejde o ZK-SNARK) v `OmnisConfidenceGate`.
   - Pro `STANDARD_USER` jsou z výstupu odebrány surové technické metatagy (`[TELEMETRY]`, interní metriky pnutí), zatímco `ADMIN_OPERATOR` vidí plnou forenzní telemetrii.

---

### 2.2 Serverová exekuční linka (FastAPI + Server Vault + PostgreSQL 17 Multi-Engine)

```mermaid
flowchart TD
    REQ["POST /api/v1/inference/* | /api/v3/omnis/process | /api/omnis/synthesize-5phases"] --> DG1[Gatekeeper G1-G6 Input Validation]
    DG1 -->|PASS| VAULT["secret_vault (AES-GCM KEK: VAULT_MASTER_KEY) -> LLM Cascade"]
    VAULT --> P1[Fáze 1: Dekonstrukce & Domény]
    P1 --> P2[Fáze 2: 8D Křížení & Pákový bod]
    P2 --> P3["Fáze 3: Win-Win-Win (0.25, 0.30, 0.25, 0.20)"]
    P3 --> P4[Fáze 4: Konkrétní Artefakt]
    P4 --> P5["Fáze 5: Harmonický průměr H_w 8D - penalizace + Red-Teaming"]
    P5 --> RISK[ConsequenceRiskAnalyzer T+1..T+N & Shannon S < 2.08]
    RISK --> DG2[Gatekeeper G1-G6 Output Validation]
    DG2 --> SER[_serialize_model Pydantic v2 / dataclass asdict -> JSON]
    SER --> PG[PostgreSQL 17: pgvector 64D + halfvec 768 + Apache AGE + zk_audit_ledger]
```

#### Klíčové serverové komponenty, Fail-Closed Runtime a sjednocení formulek
- **`backend/config.py`, `backend/database.py` & `alembic/` (Fail-Fast DB + Verzované migrace):**
  - V produkčním prostředí (`ENV=production`) je přísně zakázán tichý in-memory mock fallback (`_MockSession`, `_NullSessionFactory`, `_SyncMockSession`; včetně fail-closed kontrol v `knowledge_synthesis.py` a `zk_ledger_service.py`). Chybějící `DATABASE_URL`, neplatná produkční tajemství (`validate_production_secrets`) nebo nedostupná PostgreSQL vyvolají okamžitý pád při startu, případně `DatabaseUnavailableError` mapovaný na HTTP `503 Service Unavailable`.
  - Veškeré DDL změny schématu jsou spravovány verzovaným systémem **Alembic** (`alembic.ini`, `alembic/env.py` pro async SQLAlchemy, řetězec `0001_initial_schema` → `0002_schema_variable_parity` → `0003_vault_telemetry_and_slot_aliases` → `0004_iam_users_sessions_quotas` → `0005_orthogonal_8d_weights_and_deep_dive` → `0006_rate_limit_and_breaker` → `0007_dual_space_hybrid_rag`) spouštěným deterministicky uvnitř `init_db()` bez tichého polykání migračních chyb.
- **`backend/main.py`, `Caddyfile` & `docker-compose.yml` (Deterministický `lifespan`, `/livez` & `/readyz`, HTTPS & OWASP hlavičky):**
  - `lifespan` provádí synchronní `await _initialize_runtime_state(application)` (DB konektivita + Alembic migrace + dešifrování a seed Server Vaultu) ještě **před `yield`**; příznak `app.state.ready = True` se nastaví až po dokončení všech fází.
  - Sonda `GET /livez` ověřuje pouze běh ASGI procesu (`200 OK`), zatímco `GET /readyz` (používaný v `docker-compose.yml`, `Dockerfile` a při deploy rollbacku) provádí živý dotaz `SELECT 1`, kontroluje příznaky `ready` / `vault_loaded` / `migrations_applied` a vylučuje mock režim — při selhání vrací HTTP `503`.
  - Middleware `enforce_https_in_production` v `ENV=production` blokuje nešifrovaný HTTP provoz mimo loopback a health sondy (HTTP `403`); **`Strict-Transport-Security` (HSTS) nastavuje výhradně `Caddyfile` (`M-12`, TLS terminace)**, zatímco `add_owasp_security_headers` ve FastAPI nastavuje ostatní OWASP hlavičky (`CSP: default-src 'none'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Permissions-Policy`, `Cross-Origin-Resource-Policy`, `Cross-Origin-Opener-Policy`) a na trasách `/api/auth/`, `/api/admin/`, `/api/v1/admin/` a `/api/user/` vynucuje `Cache-Control: no-store, max-age=0` + `Pragma: no-cache`.
  - Middleware `CORSMiddleware` povoluje výhradně explicitní `ALLOWED_ORIGINS` (v produkci výchozí `https://omnisbysuseto.duckdns.org`, bez wildcard regexů `*.duckdns.org` / `*.run.app`) s `allow_credentials=False`.
- **`backend/security/__init__.py` & `backend/security/gateway_guard.py` (Gateway Auth Guard):**
  - Modul `backend/security/__init__.py` přímo exportuje `AuthenticatedCaller` a `verify_omnis_auth` bez záložního `None` fallbacku (eliminuje `AssertionError` při registraci `POST /api/v1/inference/analyze` v `backend/routers/inference.py`).
  - `gateway_guard.py` načítá `get_db` líně přes asynchronní závislost `Depends(_get_db_dependency)` a `is_mock_session` uvnitř `_resolve_active_db_user`, čímž bezpečně přerušuje kruhový import s `backend.database`.
- **`backend/auth_router.py`, `backend/security/auth_utils.py`, `backend/dashboard_router.py` & `backend/auth_strategy.py` (Bezpečný Bootstrap, JWT, WS & Fail-Closed RBAC):**
  - Odstraněn hardcoded root administrátorský e-mail; veřejná registrace `/api/auth/register` i Google Sign-In `/api/auth/google` zakládají vždy jen neschválené účty `STANDARD_USER` a vyžadují heslo min. **12 znaků**. Všechny veřejné auth endpointy (`/login`, `/register`, `/google`, `/bootstrap-admin`) jsou chráněny sliding-window rate limiterem (`15` pokusů / `60 s` s odpovědí `HTTP 429` + `Retry-After`).
  - První účet `ADMIN_OPERATOR` se vytváří jednorázově přes `POST /api/auth/bootstrap-admin` s kryptografickým ověřením `ADMIN_BOOTSTRAP_TOKEN` (min. 16 znaků) a volitelného `BOOTSTRAP_ADMIN_EMAIL` přes `hmac.compare_digest`; po aktivaci prvního administrátora se endpoint trvale uzamkne (`HTTP 409 Conflict`).
  - `create_access_token` / `decode_access_token` přidávají a ověřují claimy `iat`, `jti`, `iss` (`omnis-apex`) a `token_type = "access"`; WebSocket `/api/dashboard/ws/metrics` autentizuje primárně přes `Authorization` hlavičku / `bearer.<jwt>` subprotokol (v produkci zakazuje token v query parametru) a ověřuje `is_active && is_approved` v DB.
  - Strategie `AdminOperatorStrategy`, `StandardUserStrategy` i `AuditorStrategy` ověřují provozní sekrety fail-closed přes SHA-256 hash (`OMNIS_*_SECRET_HASHES`) bez možnosti obejití.
- **`backend/security/rate_limit_guard.py`, `backend/remote_config_router.py`, `backend/routers/omnis_v3.py`, `backend/cognitive.py` & `backend/multi_agent_orchestrator.py` (LLM/OCR Limity & Kvóty):**
  - Endpointy `POST /api/v1/inference/cascade`, `POST /api/v3/omnis/process`, `POST /api/query`, `POST /api/query/stream`, `POST /api/adversarial-review` a `POST /api/multi-agent/deliberate` vynucují striktní Pydantic v2 délkové a typové limity (`backend/schemas/base.py`, `CascadeInferenceRequest` / `HybridOmnisProcessRequest` s `extra="forbid"`, `max_length=16000`), validaci rolí a módů kaskády, whitelist modelů z `model_registry` a `asyncio.wait_for` timeout (`HTTP 504`). Stejná horní omezení vstupů (`max_length`) jsou vynucena i v `backend/epistemic.py` (`DocumentIngestRequest`).
  - `InferenceRateLimiter` běží ve víceprocesové topologii Gunicorn (`--workers 4`) nad PostgreSQL 17 bez in-memory SPOF v `ENV=production`: krátkodobá `BURST` okna (60 s) ukládá atomickým `INSERT ... ON CONFLICT DO UPDATE RETURNING` do `UNLOGGED` tabulky `public.rate_limit_burst_buckets`, zatímco denní kvóty a billing do běžné **logged** tabulky `public.daily_quota_usage` (chráněná proti vynulování při crashi PG17); výpadek DB v produkci propaguje fail-closed `DatabaseUnavailableError` (`HTTP 503`). Všechny `HTTP 429` odpovědi vystavují `X-Omnis-Retry-Scope` (`BURST` vs `DAILY_QUOTA`), `X-RateLimit-Limit`, `X-RateLimit-Remaining: 0` a `Retry-After` (`BURST`: `[5, 300]` s; `DAILY_QUOTA`: `[5, 86400]` s do UTC půlnoci).
  - Endpointy `/api/v1/inference/vision-ocr`, `/api/v1/inference/document-extract`, `/api/query` a `/api/query/stream` ověřují limit velikosti před i po Base64 dekódování (`MAX_UPLOAD_DECODED_BYTES=10485760`, `HTTP 413`), kontrolují magic bytes (JPEG, PNG, WEBP, GIF, PDF, DOCX, UTF-8 text bez SVG/HTML/PE/ELF hlaviček -> `HTTP 415`) a sanitizují názvy souborů.
- **`backend/vault_config_service.py` & `backend/remote_config_router.py` (Server Vault & Remote Config):**
  - Centralizuje šifrované klíče poskytovatelů v PostgreSQL 17 tabulce `secret_vault` (obálkové šifrování pomocí `VAULT_MASTER_KEY` v `backend/security/vault_crypto.py`), katalog modelů (`model_registry`), verzované systémové prompty/persony/OCR politiky (`prompt_policies`, vč. `omnis_8d_orthogonal_v46`) a feature flagy / verze APK / kvóty (`runtime_config`). Jediným zdrojem pravdy je `backend/config/omnis_manifest.json` ověřovaný fail-closed skriptem `scripts/verify_ssot_manifest.py`.
  - Administrátorské endpointy `/api/v1/admin/vault/keys*`, `/api/v1/admin/config/{models,prompts,flags}` umožňují živou rotaci klíčů, otestování slotu (`POST .../test`) i změnu promptů bez restartu nebo rekompilace klienta.
- **`backend/routing/adaptive_semantic_router.py` (3-Tier Router & Dual-Space Hybrid RAG — `IMPLEMENTED_UNWIRED`):**
  - Připravený modul (zatím nezapojen v živé cestě před `assemble_omnis_cognitive_cycle`) pro směrování dotazů do `TIER_0_CACHE` (kosinová shoda ≥ `0.96` při shodné `policy_version`, `domain_context`, `embedding_model_id`, `embedding_dim` a owner/RBAC autorizaci), `TIER_1_FAST_ECO` (`gemini-3.5-flash-lite`, `sigma < 0.20`, až 70 % komprese) nebo `TIER_2_FULL_AKGE` (plný 5fázový 8D cyklus, eskalace `gemini-3.8-flash` při `sigma >= 0.60`, kritické ose nebo `DomainContext.CONSUMER_LEGAL`).
  - SQL generátor `build_dual_space_hybrid_rrf_sql` kombinuje dense `embedding_v2 halfvec(768)` (nebo offline-paritní `vector(64)`), sparse `content_tsv` (`public.omnis_unaccent_simple` GIN) a `age_node_code` přes Reciprocal Rank Fusion. Výkon HNSW indexu (`p95 < 25 ms`, zákaz `Seq Scan`) kontroluje `scripts/verify_hnsw_explain.py`.
- **`backend/gateway/gatekeeper.py` (`GatekeeperG1G6`):** Dual-Gate kontrola vstupu i výstupu před maticí dopadů. Jakákoli anomálie (`NaN`/`Inf`, nulový vektor, prompt injection, social scoring, neexistující `SYS -> LAW` cesta nebo překročení horního sanity capu Shannonovy entropie $S \ge 2.08$ natů nad $\ln(8) \approx 2.07944$) vyhodí `GatekeeperChainException` a zapíše SHA-256 auditní stopu.
- **`backend/omnis_pipeline.py` (`phase_5_impact_matrix_and_reflection`):** Výpočet finálního skóre dopadu striktně využívá **AKGE-8D ořezaný vážený harmonický průměr** s minimální vahou $w_{\min} = 0.04$:
  $$H_w = \frac{1}{\sum_{d=1}^{8} \frac{w_d}{\max(\min(s_d, 1.0), 0.01)}} - p_{\text{red\_team}}$$
  Tento vzorec garantuje, že kritické selhání jediné dimenze (např. bezpečnostní nebo právní bariéra `0.08`) propíše odpovídající veto penalizaci do celkového skóre.
- **`backend/engine.py`, `backend/engine_router.py`, `backend/dev.py`, `backend/gemini_service.py`:** Všechny vstupní body jednotně používají `await assemble_omnis_cognitive_cycle(...)`, serverový klíčový fond krmený z `secret_vault`, sdílenou telemetrii `token_telemetry_service` (`backend/dev_router.py` je pouze re-export shim do připojeného `backend/dev.py`) a helper `_serialize_model()`.
- **`backend/app/llm_cascade.py`:** Serverová cloudová LLM kaskáda (`groq` → `gemini` → `openrouter`) s vlastním `ProviderCircuitBreaker` (`CLOSED`/`OPEN`/`HALF_OPEN`; thread-safe `HALF_OPEN` single-probe zámek `half_open_probe_in_flight` + `release_probe_lock()` brání thundering herd; interní per-provider burst `parse_retry_after_seconds` ořezává `Retry-After` do `[5, 300]` s, zatímco denní kvóty v `rate_limit_guard.py` a Android klient `HttpResponseTelemetry.kt` / `OmnisCircuitBreaker.kt` podporují `[5, 86400]` s do UTC půlnoci).
- **`backend/db/init.sql`, `backend/graph/age_repository.py` & `backend/app/db_engine.py`:** PostgreSQL 17 s `pgvector` dual-space (`embedding_64d` 64D HNSW `m = 16, ef_construction = 128` + z migrace `0007` `embedding_v2 halfvec(768)` HNSW `m = 16, ef_construction = 64` + `content_tsv` GIN; pro čistý bootstrap je vždy nutné spustit `alembic upgrade head`), `Apache AGE` grafem `omnis_causal_graph` (TLS spojení přes `build_pg_ssl_context()`, oprávnění ke schématu `ag_catalog` a dynamickému grafovému namespace pro `omnis_app_rw`, lock-free `CsrGraphSnapshot` + `LISTEN omnis_graph_invalidated`), `retraction_watch_blacklist`, append-only `zk_audit_ledger` (`pg_advisory_xact_lock`, anti-UPDATE/DELETE/TRUNCATE triggery, `omnis_app_rw` má `SELECT, INSERT` + sekvenci bez `UPDATE/DELETE/TRUNCATE`, `omnis_audit_append` `INSERT, SELECT`) s jedinou kanonickou formulí `OMNIS-ZK-PROOF||<prev_hash>||<query_hash>||<r:.4f>||<tier>||<nonce>[||OVERRIDE_ACTIVE]` a `ElectricSQL 1.8.1` replikační publikací `electric_publication_default` (`max_slot_wal_keep_size=2GB`).

---

## 🔄 ČÁST III: KOMPLETNÍ ANALÝZA A KONSOLIDACE GITHUB ACTIONS WORKFLOWS

Historické duplicitní pipelines v `.github/workflows/` byly sloučeny do **2 produkčních workflow** pro jedinou autoritativní cestu QA a nasazení:

1. **`.github/workflows/production-ci-cd.yml`** — *O.M.N.I.S. APEX v4.6.0-GA Production CI/CD*:
   - **`backend-security-and-quality-gate`** (`ubuntu-latest`, Python 3.11): `py_compile` (`backend scripts alembic tests`), `ruff check backend/ scripts/ tests/`, `bandit -ll`, `radon cc --max B`, `./scripts/pre_deletion_gate.sh`, `./scripts/verify_and_clean_legacy.sh --verify-only`, `python3 scripts/verify_ssot_manifest.py`, `python3 scripts/verify_hnsw_explain.py --self-test`, `pytest backend/ tests/ --cov=backend --cov-branch --cov-fail-under=80`, `verify_quality_gate.py`.
   - **`android-detekt-and-unit-tests`** (JDK 17 Temurin, Android SDK): Kotlin statická analýza Detekt + `:app:testDebugUnitTest --no-daemon --stacktrace`.
   - **`android-release-build-and-checksums`**: Vynucení podpisového keystore na produkčních tazích (`refs/tags/v*`) a větvích (`refs/heads/release/*`) — při chybějících sekretech job okamžitě selže (`exit 1`); mimo release větve povolen pouze neprodukční build `UNSIGNED_DEBUG_ONLY` s prefixem artefaktů `UNSIGNED-DEBUG-`. Generuje `SIGNING_STATUS.txt` a `SHA256SUMS.txt`.
   - **`sonarcloud-quality-gate`**: Podmíněná analýza při vyplněném `SONAR_TOKEN`.
2. **`.github/workflows/deploy.yml`** — *Deploy Production Android Release & Sovereign Stack*:
   - **`verify_gates_and_release`**: Spustí `pre_deletion_gate.sh`, `verify_and_clean_legacy.sh --verify-only`, `python3 scripts/verify_ssot_manifest.py`, `python3 scripts/verify_hnsw_explain.py --self-test`, `:app:testDebugUnitTest`, vynutí podpisový keystore (`UNSIGNED-DEBUG-` je povolen pouze při ručním `workflow_dispatch` s `allow_unsigned_debug=true` a nikdy nepublikuje Release), sestaví Release AAB/APK mířící na `OMNIS_BACKEND_URL` (výchozí `https://omnisbysuseto.duckdns.org`) a výhradně pro podepsané tagy `v*.*.*` (`OMNIS_SIGNING_STATUS == 'SIGNED'`) publikuje GitHub Release (`v4.6.0-GA`).
   - **`deploy_to_oci_ampere`**: Při tagu `v*.*.*` nebo volbě `deploy_oci_backend: true` (s nastaveným `OCI_VM_HOST`) provede deterministický `git fetch --tags --force origin && git checkout --force "${TARGET_SHA}"` v `/opt/omnis`, sestaví stack a ověří až 24 pokusy návratový kód `HTTP 200` na `http://127.0.0.1:8000/readyz` včetně automatického rollbacku na `PREV_SHA` při selhání.
3. **Supply-Chain SHA Pinning & Dependabot (`.github/dependabot.yml`):**
   - Všechny GitHub Actions v obou workflows jsou připnuty k ověřeným 40znakým commit SHA a jejich týdenní aktualizace pro ekosystém `github-actions` spravuje `.github/dependabot.yml`.

---

## 📂 ČÁST IV: TOPOLOGICKÝ VAULT INDEX (`_OMNIS_VAULT/`) A INTEGRITA MAPY

Veškeré ontologické registry, matice dopadů, referenční orchestrátor a záznamy o vadách a opravách jsou vedeny v `_OMNIS_VAULT/` pod kontrolou deterministických SHA-256 kontrolních součtů ověřovaných skriptem `./scripts/pre_deletion_gate.sh`:

- `_OMNIS_VAULT/00_OMNIS_MASTER_INDEX.md` — Hlavní index závislostí a SHA-256 otisků
- `_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json` — Strojově čitelný topologický graf (`topology_version = "4.6.0-GA"`, `room_schema_version = 19`, 26 `OmnisTab` tras, 2 CI workflows, Zero-Secret + Server Vault)
- `_OMNIS_VAULT/01_EPISTEMIC_PLANE/entities_registry.json` (`NODE-EPI-001`) — Domény, RBAC entity a inventář tabulek PostgreSQL 17 včetně Server Vaultu
- `_OMNIS_VAULT/02_SYNTHETIC_PLANE/apex_impact_matrices.json` (`NODE-SYN-001`)
- `_OMNIS_VAULT/03_PRAXEOLOGICAL_PLANE/code_artifacts/OmnisOrchestrator.kt` (`NODE-PRX-001`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/defect_registry.md` (`ERR-001`..`ERR-012`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/remediation_blueprints.md` (`FIX-001`..`FIX-005`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/impact_verifications.md` (`IMP-001`..`IMP-010`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/execution_roadmap.md` (`STEP-001`..`STEP-012`)

---

## 🛡️ ČÁST V: ARCHITEKTONICKÁ MATICE VYTVRZENÍ (`[FIX-01]`–`[FIX-12]`) A TESTOVACÍ SADA (`tests/`)

| Uzel | Rozsah | Ověřená implementace |
| :--- | :--- | :--- |
| **`[FIX-01]`** | `backend/database.py`, `backend/config.py`, `backend/main.py` | Zákaz `_MockSession`, `_NullSessionFactory` a `_SyncMockSession` při `ENV=production`; `DatabaseUnavailableError` -> HTTP `503`. |
| **`[FIX-02]`** | `backend/db/init.sql` | Odstranění neplatných `GRANT` na neexistující PG schema; oprávnění nad `ag_catalog` a dynamickým grafovým namespace pro `omnis_app_rw`. |
| **`[FIX-03]`** | `backend/main.py`, `backend/config.py` | Explicitní `ALLOWED_ORIGINS` (výchozí `https://omnisbysuseto.duckdns.org`), zrušení wildcard regexů, `allow_credentials=False`. |
| **`[FIX-04]`** | `backend/security/rate_limit_guard.py`, `backend/main.py`, `backend/remote_config_router.py` | `CascadeInferenceRequest` (`extra="forbid"`), whitelist modelů, magic-bytes & Base64 limit (`413`/`415`), timeout `504`, sliding-window rate limit + denní kvóty (`429`). |
| **`[FIX-05]`** | `backend/main.py` | Synchronní `await _initialize_runtime_state(application)` pro DB, Alembic a Vault před `yield`; fail-fast v produkci. |
| **`[FIX-06]`** | `backend/main.py`, `docker-compose.yml`, `Dockerfile`, `Caddyfile`, `scripts/*` | Oddělení `/livez` (200) a `/readyz` (`SELECT 1` + migrace + Vault + zákaz mocku -> 200/503). |
| **`[FIX-07]`** | `.github/workflows/production-ci-cd.yml`, `.github/workflows/deploy.yml`, `scripts/release_v4_5_0.sh` | Povinné podepisování release tagů a větví (`exit 1` bez keystore); mimo release pouze `UNSIGNED_DEBUG_ONLY` / `UNSIGNED-DEBUG-`. |
| **`[FIX-08]`** | `.github/workflows/deploy.yml` | Deterministický checkout `TARGET_SHA` a ověření `HTTP 200 /readyz` s automatickým rollbackem na `PREV_SHA`. |
| **`[FIX-09]`** | `backend/auth_router.py`, `backend/auth_strategy.py`, `backend/config.py` | Zrušení hardcoded admin e-mailu, 12znakové min. heslo, jednorázový `POST /api/auth/bootstrap-admin` (HTTP 409 lock), fail-closed SHA-256 strategie. |
| **`[FIX-10]`** | `alembic.ini`, `alembic/env.py`, `alembic/versions/0001..0007`, `backend/database.py` | Verzované migrace Alembic `0001` → `0007` (bez stínícího `alembic/__init__.py`, s automatickým rozšířením `alembic_version.version_num` na `VARCHAR(64)`) spouštěné deterministicky v `init_db()`. |
| **`[FIX-11]`** | `conftest.py`, `tests/test_*.py`, `backend/tests/test_*.py`, `app/src/test/java/com/example/**` | Izolovaná pytest/unittest sada (`test_prod_db_failfast.py`, `test_cors_policy.py`, `test_auth_and_bootstrap.py`, `test_payload_limits_and_ratelimit.py`, `test_schema_variable_parity.py`, `test_security_and_db_audit.py`) + Android/Robolectric testy (`HttpResponseTelemetryParserTest`, `OmnisCircuitBreakerTelemetryTest`, `ReadinessProbeRepositoryTest`, `ChatStatusBannerTest`, `ProductionAuditHardeningTest`). |
| **`[FIX-12]`** | `.github/workflows/*.yml`, `.github/dependabot.yml` | Všechny akce připnuty na ověřené 40znaké commit SHA a týdenní aktualizace přes `.github/dependabot.yml`. |
| **Parita Android telemetrie & UX** | `HttpResponseTelemetry.kt`, `OmnisCircuitBreaker.kt`, `ResilienceManager.kt`, `ReadinessProbeRepository.kt`, `OmnisGeminiClient.kt`, `OmnisSyncRepository.kt`, `OmnisApiGatewayClient.kt`, `OmnisViewModel.kt`, `ChatStatusBanner.kt`, `SyncStatusComponent.kt`, `DbHealthSection.kt`, `CoreTelemetryHubView.kt`, `rate_limit_guard.py` | Sdílený 1s odpočet `HTTP 429 Retry-After` (dual-scope: `BURST`/fallback `[5, 300]` s, `DAILY_QUOTA` `[5, 86400]` s, `failureThreshold = 2`, `cooldown = 15 s`), čestné `X-RateLimit-*` a `X-Omnis-Retry-Scope` hlavičky, `GET /readyz` sonda (`404 -> /healthz` fallback bez klamných metrik), `ADMIN_OPERATOR` override dialog, `48.dp` dotykové cíle, `WorkManager` guard (`SyncStatusComponent.kt`), HTTPS `network_security_config.xml` + `requireSecureBackendUrl`. |
| **Parita menu, `Kokpit` & doplnění souborů (`M-01`–`M-09`)** | `OmnisStrings.kt`, `UserDrawerContent.kt`, `AdminDrawerContent.kt`, `OmnisCockpitView.kt`, `OmnisAuthService.kt`, `alembic/script.py.mako`, `pyproject.toml`, `local.properties.example`, `tests/test_missing_files_and_hardening.py` | 100% parita 26 tras ve 4 sekcích menu, RBAC náhled `Switch to User`/`Switch to Admin`, potvrzovací dialog mazání vláken, reálná data na `Kokpit` bez fallback čísel, doplnění chybějících šablon/`__init__.py` a defenzivní ošetření výjimek (`CancellationException`, `asyncio.CancelledError`, logování rollbacků). |
| **Testovací provoz & Go/No-Go** | `TEST_OPERATION_PROTOCOL.md` | Provozní protokol testovacího provozu (`[ROLE-01]`–`[ROLE-06]`), E2E kouřové testy na OCI, prahy monitoringu, rollback spouštěče a Go/No-Go kontrolní matice. |
| **Master Unification (`v4.5.1-GA`)** | `PanelUiState.kt`, `TensorMonitorService.kt`, `TopologicalInferenceEngine.kt`, `AkgeTensorKernel.kt`, `GatekeeperG1G6.kt`, `OmnisLegalOcrEngine.kt`, `OmnisPromptGateway.kt`, `PromptGatewayReviewModal.kt`, `ChatStatusBanner.kt`, `OmnisModularBottomSheet.kt`, `DevPromptLab.kt`, `ProductionAuditView.kt`, `OctagonDashboard.kt`, `backend/*` | Sjednocení SSOT kontraktů: separace `/readyz` vs. `CircuitBreakerState` vs. `LocalQuotaStatus`, ortogonální polarita ($\sigma < 0,85$ vs. $C \in [0;1]$), dynamická Eulerova charakteristika $\chi = \beta_0 - \beta_1 + \beta_2$ a bifurkace $S < 2,08$, zpřesnění norem `G1`–`G6`, izolace `§ 2161 odst. 5 OZ` na `DomainContext.CONSUMER_LEGAL`, kanonický katalog **4 cloudových modelů** (`gemini-3.5-flash-lite`, `gemini-3.8-flash` od 1.1.2027 `$1.50/$7.50`, `llama-3.3-70b-versatile`, `openrouter/free`; bez lokální `gemma4`/Ollama a `gemini-2.5-flash`), HSTS výhradně v `Caddyfile`, release/debug `network_security_config.xml`, SQLCipher `4.9.0` (16 KB page size), nativní validace `AQ.` klíčů, transparentní billing/FX a M3 responzivita (`320.dp`–`412.dp`, `48.dp` dotykové cíle, `PanelUiState<T>`). |
| **Aplikovaná Fáze P0 (`M-01`–`M-12`)** | `alembic/env.py`, `backend/db/init.sql`, `backend/schemas/akge.py`, `backend/csr_graph.py`, `backend/latent_causal_engine.py`, `backend/database.py`, `backend/graph/age_repository.py`, `backend/multi_agent_orchestrator.py`, `backend/domain_dictionaries.py`, `backend/apex_orchestrator_engine.py`, `backend/autopoiesis.py`, `backend/dev.py`, `backend/dev_router.py`, `backend/engine_router.py`, `backend/main.py`, `Caddyfile`, `AkgeTensorKernel.kt`, `UserAuthService.kt`, `OmnisGeminiClient.kt`, `HttpResponseTelemetry.kt`, `OmnisCircuitBreaker.kt`, `SystemPermissionManager.kt`, `PermissionsOnboardingView.kt`, `SpeechToTextManager.kt`, `SpeechController.kt` | Odstraněn stínící `alembic/__init__.py`; rozšíření `alembic_version.version_num` na `VARCHAR(64)`; sjednocené append-only `omnis_app_rw` granty; kanonická ZK formule `OMNIS-ZK-PROOF||<prev_hash>||...` (append-only SHA-256/HMAC hash-chain); zákaz mock fallbacků v produkci; proxy `/v1/shape*` v Caddy; auth a zákaz `app-debug.apk` na `/download/apk`; `build_pg_ssl_context()` proti `CERT_NONE` v produkci a pro Apache AGE; vyloučení `"testclient"` z produkčního `_LOOPBACK_HOSTS`; konsolidace `dev_router.py` → `dev.py`; `com.example.data.DatabaseConfig` SSOT; `Retry-After` max `86_400L` s; kompletní `RECORD_AUDIO` runtime permission flow a `48.dp` cíle. |
| **Semantic Upgrade `v4.6.0-GA` (FÁZE 0–5)** | `backend/config/omnis_manifest.json`, `scripts/verify_ssot_manifest.py`, `alembic/versions/0006_rate_limit_and_breaker.py`, `alembic/versions/0007_dual_space_hybrid_rag.py`, `backend/routing/adaptive_semantic_router.py`, `backend/app/llm_cascade.py`, `scripts/verify_hnsw_explain.py`, `scripts/verify_cutover.sh`, `tests/test_phase1..5_*.py` | SSOT manifest & fail-closed kontrola; ortogonální 8D osy & `H_w` s `w_min = 0.04` + seed `omnis_8d_orthogonal_v46`; `UNLOGGED` burst + logged `daily_quota_usage` + `provider_breaker_state` (`LISTEN/NOTIFY`) pro `--workers 4`; dual-space RAG (`halfvec(768)` + `content_tsv` GIN `unaccent` + `age_node_code`, 64D zachováno); `adaptive_semantic_router.py` (`IMPLEMENTED_UNWIRED`: `TIER_0_CACHE`/`TIER_1_FAST_ECO`/`TIER_2_FULL_AKGE`); thread-safe `HALF_OPEN` single-probe lock; HNSW `EXPLAIN` SLA `< 25 ms` p95; fail-closed `verify_cutover.sh` bez hardcoded sekretu. |
