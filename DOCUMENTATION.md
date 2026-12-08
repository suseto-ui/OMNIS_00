# OMNIS by Suseto – Kompletní operátorský, technický a architektonický manuál (v4.5.0-GA)

**OMNIS by Suseto (Autonomous Polymathic Execution & Invariant Engine — AKGE-8D)** je transdisciplinární kognitivní architektura pro Android (Kotlin 2.0 / Jetpack Compose Material 3, `versionCode = 450`, `versionName = "4.5.0"`) integrovaná s Python FastAPI backendem, **PostgreSQL 17** (`pgvector` 64D HNSW, `Apache AGE` `omnis_causal_graph`, `pgcrypto`), **ElectricSQL 1.8.1** synchronizací a **8D tenzorovou logikou** s harmonickým vážením dopadů.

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
| **Dimenze A** | **Bezpečnostní role (RBAC)** | `STANDARD_USER` vs `ADMIN_OPERATOR` | Řídí přístup k 18 uživatelským vs 26 celkovým obrazovkám, spouštění servisních akcí a formátování odpovědi v `UnifiedResponseEvaluator`. |
| **Dimenze B** | **Kognitivní pokročilost** | `BEGINNER` vs `EXPERT` | Řídí zapnutí preflight `OmnisPromptGateway`, hustotu indikátorů v `ChatView`, úroveň vysvětlení a viditelnost diagnostických metrik. |

### 1.2 Kompletní mapa všech 26 navigačních tras (`OmnisTab`)

Veškeré trasy definuje `enum class OmnisTab` (`app/src/main/java/com/example/ui/OmnisNavigationState.kt`). Přístup je hlídán na úrovni `OmnisViewModel.setTab` i oddělených routerů `UserTabRouter.kt` (18 povolených tras) a `AdminTabRouter.kt` (všech 26 tras).

| # | `OmnisTab` ID | Router | Role | Cílový Composable / modul | Primární funkce |
| :-: | :--- | :--- | :--- | :--- | :--- |
| 1 | `CHAT` | User + Admin | `STANDARD_USER`+ | `ChatView` + `DomainDetailContent` | Hlavní kognitivní chat, `ChatStatusBanner`, hlas/OCR vstupy, ZK odznaky |
| 2 | `DASHBOARD` | User + Admin | `STANDARD_USER`+ | `OmnisCockpitView` | Rychlý operační kokpit posledního výstupu, cílů a Eco režimu |
| 3 | `NEXUS` | User + Admin | `STANDARD_USER`+ | `NexusVisualizerView` / `NexusView` | Topologie agentní sítě a interaktivní multi-agentní spolupráce |
| 4 | `MULTI_AGENT_DEBATE` | User + Admin | `STANDARD_USER`+ | `MultiAgentDebateView` | Strukturovaná oponentní debata mezi specializovanými agenty |
| 5 | `CORE_TELEMETRY` | User + Admin | `STANDARD_USER`+ | `CoreTelemetryHubView` | Hub jádrové telemetrie filtrovaný podle `UserRole` |
| 6 | `SYNC_LOGS` | User + Admin | `STANDARD_USER`+ | `SyncLogScreen` | Stav offline fronty `omnis_sync_outbox` a `SyncLogManager` |
| 7 | `GUIDE` | User + Admin | `STANDARD_USER`+ | `MethodologyView` | Metodika AKGE-8D a průvodce používáním přizpůsobený roli |
| 8 | `GOALS` | User + Admin | `STANDARD_USER`+ | `GoalTrackerView` | Správa cílů, milníků a kompenzačních úkolů |
| 9 | `SCENARIOS` | User + Admin | `STANDARD_USER`+ | `ScenarioPlannerView` | Projekce strategických scénářů z posledního záznamu |
| 10 | `ARTIFACTS` | User + Admin | `STANDARD_USER`+ | `ArtifactGalleryView` | Galerie generovaných artefaktů s exportem a mazáním |
| 11 | `MEMORY` | User + Admin | `STANDARD_USER`+ | `MemoryView` | Prohlížeč konsolidovaných paměťových fragmentů a sémantická injektáž |
| 12 | `ANALYTICS` | User + Admin | `STANDARD_USER`+ | `OctagonDashboard` | 8D Radarová diagnostika, simulace skóre, komparace a fixace domén |
| 13 | `CAUSAL_SIMULATOR` | User + Admin | `STANDARD_USER`+ | `CausalSimulatorView` | Interaktivní kauzální simulátor dopadů nad bazálním záznamem |
| 14 | `DIALECTICS` | User + Admin | `STANDARD_USER`+ | `DialecticEngineView` | Dialektický engine (teze–antiteze–syntéza) napojený do chatu |
| 15 | `TENSOR_OVERSIGHT` | User + Admin | `STANDARD_USER`+ | `TensorOversightView` | Dohled nad tenzorovým pnutím $\sigma$ a stabilitou výpočtu |
| 16 | `SETTINGS` | User + Admin | `STANDARD_USER`+ | `SettingsView` | Nastavení režimu `BEGINNER`/`EXPERT`, TTS a síťové konfigurace |
| 17 | `PROFILE` | User + Admin | `STANDARD_USER`+ | `ProfileScreen` | Profil uživatele, role a lokální zabezpečení účtu |
| 18 | `REPUTATION` | User + Admin | `STANDARD_USER`+ | `UserProgressDashboard` | Přehled pokroku, reputace a konzistence práce se systémem |
| 19 | `APEX_DASHBOARD` | Admin Only | `ADMIN_OPERATOR` | `ApexTelemetryDashboardView` | Agregovaná telemetrie APEX orchestrátoru a stability systému |
| 20 | `ADMIN` | Admin Only | `ADMIN_OPERATOR` | `AdminHubView` (`AdminDbHealthCard`) | Diagnostika `omnis_encrypted_db`, `omnis_sync_outbox`, self-healing, JWT test |
| 21 | `NODES` | Admin Only | `ADMIN_OPERATOR` | `CognitiveNodesView` | Správa naučených kognitivních uzlů a čištění synchronizovaných dat |
| 22 | `MATRIX` | Admin Only | `ADMIN_OPERATOR` | `OctagonDashboard` (Admin view) | Operátorský přímý vstup do 8D matice a korekčních akcí |
| 23 | `TELEMETRY` | Admin Only | `ADMIN_OPERATOR` | `TelemetryDashboardView` | Nízkoúrovňové interní logy telemetrie a správa vyrovnávací paměti |
| 24 | `TEST_SEMANTIC` | Admin Only | `ADMIN_OPERATOR` | `TestSemanticChatView` | Laboratoř pro testování sémantických vah a re-syntéz |
| 25 | `DEV_PROMPT_LAB` | Admin Only | `ADMIN_OPERATOR` | `DevPromptLab` | Ladění prahů `OmnisPromptGateway`, simulace chyb a LLM analýza logů |
| 26 | `PRODUCTION_AUDIT` | Admin Only | `ADMIN_OPERATOR` | `ProductionAuditView` | Produkční audit databáze a promazávání starých záznamů (`daysOld = 14`) |

> **Poznámka k RBAC izolaci:** Pokus `STANDARD_USER` o navigaci na libovolnou z tras 19–26 je zachycen v `OmnisViewModel.setTab` i ve výchozí větvi `UserTabRouter` a bezpečně přesměrován zpět na `OmnisTab.CHAT`.

---

## ⚙️ ČÁST II: HLOUBKOVÉ PROVÁZÁNÍ LOGIKY A ZPRACOVÁNÍ VÝSTUPŮ (END-TO-END)

### 2.1 Klientská exekuční linka (Android: `OmnisViewModel` → `OmnisGeminiClient` → Room v19)

```mermaid
sequenceDiagram
    autonumber
    participant UI as ChatView / Cockpit
    participant VM as OmnisViewModel
    participant GW as OmnisPromptGateway & Sanitizer
    participant DB as Room v19 (SQLCipher) + Outbox
    participant CLI as OmnisGeminiClient (AkgeInterceptor)
    participant MON as TensorMonitor + AkgeTensorKernel
    participant OUT as UnifiedResponseEvaluator + ZK

    UI->>VM: sendQuery(rawPrompt)
    VM->>VM: Anti-spam & Empty guard
    alt Režim EXPERT + Gateway ON
        VM->>GW: Preflight scoring (hrozby/hustota)
    end
    VM->>DB: Insert user OmnisRecord + omnis_sync_outbox
    VM->>CLI: synthesize(sanitizedPrompt, role, ecoMode)
    CLI->>CLI: OmnisPromptSanitizer + OmnisSemanticCache
    CLI->>CLI: Gatekeeper G1-G6 + 6-Gate RefusalLadder + Komprese f(σ)
    alt Online Kaskáda dostupná
        CLI->>CLI: Sovereign Backend Proxy -> Client KeyPool (Slots 1-3)
        Note right of CLI: HTTP 429 Sync Retry-After [5..300s] do defense & gateway CircuitBreaker
    else Jistič OPEN nebo offline klíče
        CLI->>CLI: Offline Room simulace / deterministicOmnisSynthesis()
    end
    CLI-->>VM: Surový výstup + doménové vektory
    VM->>MON: shouldTriggerSelfHealing() -> max 1x autokorekční smyčka
    VM->>MON: AkgeTensorKernel.calculateWeightedHarmonicMean() (H_w)
    VM->>OUT: OmnisConfidenceGate.generateZkCommitment(OMNIS-ZK-PROOF)
    VM->>OUT: evaluateResponseForRole(STANDARD_USER vs ADMIN_OPERATOR)
    OUT->>DB: Insert assistant OmnisRecord + ZK odznak + Outbox
    DB-->>UI: StateFlow reaktivní vykreslení + ChatStatusBanner
```

#### Kritické mechanizmy na straně Androidu
1. **Stav jističe a `ChatStatusBanner` (SOP režim):**
   - Pokud není dostupné síťové připojení ani `Sovereign Backend Proxy` a v `KeyPool` (Sloty 1–3) chybí platný klíč (případně jistič `OmnisCircuitBreaker` přejde po `HTTP 429`/`5xx` do stavu `OPEN` na dobu `Retry-After` oříznutou do `[5, 300]` s), aplikace nezamrzne: přepne se do **deterministického záložního režimu**.
   - Stav obou instancí jističe (`defense.OmnisCircuitBreaker` sledovaného z `OmnisViewModel` přes `telemetry.drop(1)` i `gateway.OmnisCircuitBreaker` pro REST kaskádu) se synchronizuje bez falešných výpadků při startu ani v testovacím režimu (`DatabaseConfig.isTesting`).
   - `ChatStatusBanner` rozlišuje **OPEN** (časovač cooldownu) a **CLOSED bez online klíče** (diagnostický SOP návod pro doplnění klíčů nebo kontrolu backendu a tlačítko pro reset jističe).
2. **Modely a Eco/Cascade fallback (`OmnisGeminiClient` & `GeminiModelPricing`):**
   - Kaskáda používá výhradně platné identifikátory modelů: `gemini-3.5-flash`, `gemini-2.5-flash`, `gemini-flash-latest`, `gemini-3.1-flash-lite-preview` (a pro vision `gemini-2.5-flash` / `gemini-3.5-flash` / `gemini-2.5-pro`). Neplatná referenční jména (`gemini-3.8-flash`) byla odstraněna a ceny doplněny do `GeminiModelPricing.kt`.
3. **Konečná úprava výstupu (`UnifiedResponseEvaluator` + ZK):**
   - Před uložením a vykreslením projde odpověď bránou `GatekeeperG1G6`, vypočítá se vážený harmonický průměr 8D (`AkgeTensorKernel`) a podepíše se řetězcem `OMNIS-ZK-PROOF||...` v `OmnisConfidenceGate`.
   - Pro `STANDARD_USER` jsou z výstupu odebrány surové technické metatagy (`[TELEMETRY]`, interní metriky pnutí), zatímco `ADMIN_OPERATOR` vidí plnou forenzní telemetrii.

---

### 2.2 Serverová exekuční linka (FastAPI + AKGE-8D + PostgreSQL 17 Multi-Engine)

```mermaid
flowchart TD
    REQ[POST /api/omnis/synthesize-5phases / /api/process / /api/v1/inference/cascade] --> DG1[Gatekeeper G1-G6 Input Validation]
    DG1 -->|PASS| P1[Fáze 1: Dekonstrukce & Domény]
    P1 --> P2[Fáze 2: 8D Křížení & Pákový bod]
    P2 --> P3["Fáze 3: Win-Win-Win (0.25, 0.30, 0.25, 0.20)"]
    P3 --> P4[Fáze 4: Konkrétní Artefakt]
    P4 --> P5["Fáze 5: Harmonický průměr H_w 8D - penalizace + Red-Teaming"]
    P5 --> RISK[ConsequenceRiskAnalyzer T+1..T+N & Shannon S < 2.08]
    RISK --> DG2[Gatekeeper G1-G6 Output Validation]
    DG2 --> SER[_serialize_model Pydantic v2 / dataclass asdict -> JSON]
    SER --> PG[PostgreSQL 17: pgvector 64D + Apache AGE + zk_audit_ledger]
```

#### Klíčové serverové komponenty a sjednocení formulek
- **`backend/gateway/gatekeeper.py` (`GatekeeperG1G6`):** Dual-Gate kontrola vstupu i výstupu před maticí dopadů. Jakákoli anomálie (`NaN`/`Inf`, nulový vektor, prompt injection, social scoring, neexistující `SYS -> LAW` cesta nebo Shannonova entropie $S \ge 2.08$) vyhodí `GatekeeperChainException` a zapíše SHA-256 auditní stopu.
- **`backend/omnis_pipeline.py` (`phase_5_impact_matrix_and_reflection`):** Výpočet finálního skóre dopadu striktně využívá **AKGE-8D ořezaný vážený harmonický průměr**:
  $$H_w = \frac{8.0}{\sum_{d=1}^{8} \frac{1.0}{\max(\min(s_d, 1.0), 0.01)}} - p_{\text{red\_team}}$$
  Tento vzorec garantuje, že kritické selhání jediné dimenze (např. bezpečnostní nebo právní bariéra `0.08`) propíše odpovídající penalizaci do celkového skóre (`0.43` místo maskovaného aritmetického průměru `0.78`).
- **`backend/engine.py`, `backend/engine_router.py`, `backend/gemini_service.py`:** Všechny tři vstupní body jednotně používají `await assemble_omnis_cognitive_cycle(...)`, sjednocený model `gemini-2.5-flash` a helper `_serialize_model()` (který bezchybně serializuje jak Pydantic v2 `Phase1Result..Phase5Result` přes `.model_dump()`, tak `@dataclass` `ConsequenceForensicsResult` přes `dataclasses.asdict()`).
- **`backend/app/llm_cascade.py`:** Serverová LLM kaskáda (`gemma4_local` → `groq` → `gemini` → `openrouter`) s vlastním `ProviderCircuitBreaker` (`CLOSED`/`OPEN`/`HALF-OPEN`, `Retry-After` `[5, 300]` s) a kryptografickým `HMAC-SHA256-HASH-CHAIN` podpisem.
- **`backend/db/init.sql` & `backend/app/db_engine.py`:** PostgreSQL 17 s `pgvector` 64D HNSW (`m = 16, ef_construction = 128`), `Apache AGE` grafem `omnis_causal_graph` (lock-free `CsrGraphSnapshot` + `LISTEN omnis_graph_invalidated`), `retraction_watch_blacklist`, append-only `zk_audit_ledger` (`pg_advisory_xact_lock` + anti-UPDATE/DELETE/TRUNCATE triggery) a `ElectricSQL 1.8.1` replikační publikací `electric_publication_default` (`max_slot_wal_keep_size=2GB`).

---

## 🔄 ČÁST III: KOMPLETNÍ ANALÝZA A KONSOLIDACE GITHUB ACTIONS WORKFLOWS

V původním repozitáři se nahromadilo **6 samostatných souborů v `.github/workflows/`** se vzájemným překryvem, rozdílnými prahy pokrytí a nejednotnými názvy release artefaktů. Pro zachování jediné zdroje pravdy byly všechny analyzovány a následně sloučeny do **2 produkčních workflow**.

### 3.1 Přehled všech 6 analyzovaných workflows (původní stav → cílový stav)

| # | Soubor workflow | Původní spouštěče & účel | Zjištěné vady / duplicity | Rozhodnutí |
| :-: | :--- | :--- | :--- | :--- |
| 1 | **`production-ci-cd.yml`** | `push` (`main`, `master`, `develop`, `v*`), `pull_request`, `workflow_dispatch`; plný Python + Android pipeline | Nejúplnější pipeline (ruff, bandit, radon, `pre_deletion_gate.sh`, `verify_and_clean_legacy.sh`, pytest ≥ 80 %, Detekt, `:app:testDebugUnitTest`, R8 APK/AAB, `SIGNING_STATUS.txt`, `SHA256SUMS.txt`, volitelný SonarCloud) | **ZACHOVÁN (Primární QA & Release)** |
| 2 | **`deploy.yml`** | `push` na tagy `v*.*.*`, `workflow_dispatch`; produkční vydání a GitHub Release | Původně obsahoval zastaralou výchozí URL (`omnis-apex-core.duckdns.org`), postrádal `pre_deletion_gate.sh`, keystore dekódování a OCI deploy job | **ZACHOVÁN A ROZŠÍŘEN** (opraveno na `omnisbysuseto.duckdns.org`, přidány brány, podpis + `SIGNING_STATUS.txt` + `SHA256SUMS.txt` + volitelný job `deploy_to_oci_ampere`) |
| 3 | **`omnis-ci.yml`** | `push` / `PR` na `main`/`develop` | Částečná podmnožina `production-ci-cd.yml` (spouštěla starší `run_backend_audit_tests.py` a nepodepsaný `bundleRelease`, chyběl Detekt, `ruff`, `bandit`, `SHA256SUMS.txt` i APK) | **ODSTRANĚN (Duplicita #1)** |
| 4 | **`omnis-zero-cost-ci.yml`** | `push` (`main`, `master`, `v*`), `PR`, `workflow_dispatch` | Měl nižší práh pokrytí (`--cov-fail-under=75` vs `80`), instaloval chybný kořenový `requirements.txt` místo `backend/requirements.txt` a duplikoval testy. Jeho jediný unikátní job (`deploy-to-oci-ampere`) byl migrován do `deploy.yml` | **ODSTRANĚN (Migrován do `deploy.yml`)** |
| 5 | **`build-apk.yml`** | `push` na `main`, `workflow_dispatch` | Sestavoval pouze debug APK (`assembleDebug`) a přepisoval tag `latest-build` se zastaralým titulkem `"O.M.N.I.S. Latest Build (v1.0)"` | **ODSTRANĚN (Zastaralý debug build)** |
| 6 | **`quality-gate.yml`** | `push` / `PR` na `main`, `master` | Instaloval `flake8` nepoužívaný v hlavním stacku, Gradle bez `--no-daemon` a závěrečný krok SonarQube pouze simuloval statickým `echo "STATUS: QUALITY GATE BARRIER PASSED"` | **ODSTRANĚN (Neúplná / simulovaná duplicita)** |

### 3.2 Detailní specifikace 2 výsledných produkčních workflows

#### A. `.github/workflows/production-ci-cd.yml` — *O.M.N.I.S. APEX v4.5.0-GA Production CI/CD*
1. **`backend-security-and-quality-gate`** (`ubuntu-latest`, Python 3.11):
   - Instalace `backend/requirements.txt`, `pytest`, `pytest-cov`, `ruff`, `bandit`, `radon`, `httpx<0.28`.
   - Statická a bezpečnostní analýza: `py_compile`, `ruff check`, `bandit -ll`, `radon cc --max B`.
   - Strukturní parity brány: `./scripts/pre_deletion_gate.sh` a `./scripts/verify_and_clean_legacy.sh --verify-only`.
   - Větvové pokrytí: `pytest backend/ --cov=backend --cov-branch --cov-fail-under=80` + `verify_quality_gate.py`, upload `backend-coverage-xml`.
2. **`android-detekt-and-unit-tests`** (JDK 17 Temurin, Android SDK):
   - Statická analýza Kotlinu `natiginfo/action-detekt-all@v1.23.7` dle `detekt.yml`.
   - Úplná sada jednotkových a Robolectric testů `:app:testDebugUnitTest --no-daemon --stacktrace`, upload reportů.
3. **`android-release-build-and-checksums`**:
   - Volitelné dekódování produkčního keystore (`OMNIS_KEYSTORE_BASE64`); bez něj nastaví `OMNIS_SIGNING_STATUS=UNSIGNED_R8_ONLY`.
   - Sestavení minifikovaných artefaktů `:app:assembleRelease :app:bundleRelease`, vygenerování `SIGNING_STATUS.txt` a `SHA256SUMS.txt` do `release-artifacts/` (retence 30 dní).
4. **`sonarcloud-quality-gate`**:
   - Podmíněné spuštění reálné analýzy `SonarSource/sonarcloud-github-action@master` (pouze pokud je vyplněn `SONAR_TOKEN`).

#### B. `.github/workflows/deploy.yml` — *Deploy Production Android Release & Sovereign Stack*
1. **`verify_gates_and_release`**:
   - Spustí `./scripts/pre_deletion_gate.sh`, `./scripts/verify_and_clean_legacy.sh --verify-only` a `:app:testDebugUnitTest`.
   - Dekóduje volitelný `OMNIS_KEYSTORE_BASE64` a sestaví `:app:bundleRelease :app:assembleRelease` s `OMNIS_BACKEND_URL` (výchozí `https://omnisbysuseto.duckdns.org`).
   - Vygeneruje `Omnis-release.aab`, `Omnis-release.apk`, `SIGNING_STATUS.txt` a `SHA256SUMS.txt` a při tagu `v*.*.*` publikuje GitHub Release přes `softprops/action-gh-release@v2`.
2. **`deploy_to_oci_ampere`** (volitelný):
   - Spouští se při tagu `v*.*.*` nebo ručním zaškrtnutí `deploy_oci_backend: true`, pokud je nastaven secret `OCI_VM_HOST`. Přes `appleboy/ssh-action@v1.0.3` obnoví `/opt/omnis` a spustí `docker compose up --build -d`.

---

## 📂 ČÁST IV: TOPOLOGICKÝ VAULT INDEX (`_OMNIS_VAULT/`) A INTEGRITA MAPY

Veškeré ontologické registry, matice dopadů, referenční orchestrátor a záznamy o vadách a opravách (`ERR-001` až `ERR-011`) jsou vedeny v `_OMNIS_VAULT/` pod kontrolou deterministických SHA-256 kontrolních součtů ověřovaných skriptem `./scripts/pre_deletion_gate.sh`:

- `_OMNIS_VAULT/00_OMNIS_MASTER_INDEX.md` — Hlavní index závislostí a SHA-256 otisků
- `_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json` — Strojově čitelný topologický graf a úplná mapa aplikace (`topology_version = "4.5.0-GA"`, `room_schema_version = 19`, 26 `OmnisTab` tras, 2 sjednocené CI workflows)
- `_OMNIS_VAULT/01_EPISTEMIC_PLANE/entities_registry.json` (`NODE-EPI-001`)
- `_OMNIS_VAULT/02_SYNTHETIC_PLANE/apex_impact_matrices.json` (`NODE-SYN-001`)
- `_OMNIS_VAULT/03_PRAXEOLOGICAL_PLANE/code_artifacts/OmnisOrchestrator.kt` (`NODE-PRX-001`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/defect_registry.md` (`ERR-001`..`ERR-011`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/remediation_blueprints.md` (`FIX-001`..`FIX-011`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/impact_verifications.md` (`IMP-001`..`IMP-009`)
- `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/execution_roadmap.md` (`STEP-001`..`STEP-011`)
