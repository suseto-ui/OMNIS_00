# OMNIS by Suseto (O.M.N.I.S. APEX v4.5.0-GA)

**OMNIS by Suseto** (**O.M.N.I.S. APEX** — Autonomous Polymathic Execution & Invariant Engine) je transdisciplinární kognitivní architektura a exekuční platforma pro Android (Kotlin 2.0 & Jetpack Compose Material 3, **striktně online-only Zero-Secret klient**) integrovaná se sjednoceným open-source Python FastAPI backendem, **PostgreSQL 17** (`pgvector` 64D HNSW + `Apache AGE` kauzální graf + `pgcrypto` Server Vault), **ElectricSQL 1.8.1** synchronizací a striktním Zero-Fluff výstupním validátorem.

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
2. **Zero-Secret tenký klient (Android):** V APK (`BuildConfig`, `SharedPreferences`, `OmnisSecureStorage`) nejsou uloženy žádné API ani synchronizační klíče — `OmnisGeminiClient.KeyPool` při startu proaktivně vymaže případné historické sloty `custom_gemini_key_1..3` a veškeré volání AI, Vision OCR i extrakce dokumentů směruje výhradně přes autentizované backendové proxy endpointy. `OmnisViewModel.sendQuery` ověří limity vstupu, volitelný `OmnisPromptGateway` (v režimu `EXPERT`), uloží záznam do šifrované databáze **Room v19** (`omnis_encrypted_db`) + `omnis_sync_outbox` a předá dotaz `OmnisGeminiClient.synthesize`. Ten aplikuje sanitizaci (`OmnisPromptSanitizer`), `OmnisSemanticCache` a `RefusalLadderEngine`, poté volá proxy `/api/v1/inference/cascade` nebo `/api/v3/omnis/process` s hlídáním HTTP 429 `Retry-After` `[5, 300]` s v duálních jističích (`defense.OmnisCircuitBreaker` i `gateway.OmnisCircuitBreaker`). Při výpadku spojení nebo kaskády přejde rozhraní do **pohotovostního režimu jističe** bez falešné lokální AI emulace.
3. **Validace, 8D harmonizace a výstup:** Vygenerovaný text projde autokorekční smyčkou `TensorMonitorService`, výpočtem 8D harmonického průměru $H_w = 8 / \sum (1 / \max(s_d, 0.01)) - p_{\sigma}$ (`AkgeTensorKernel`), kryptografickým ZK potvrzením (`OmnisConfidenceGate.generateZkCommitment` — `OMNIS-ZK-PROOF||...`) a RBAC filtrací v `UnifiedResponseEvaluator`.
4. **Backendový průchod & Server Vault (FastAPI + PostgreSQL 17):** Všechny AI klíče jsou obálkově šifrovány v tabulce `secret_vault` pomocí `VAULT_MASTER_KEY` a spravovány za běhu z Admin Hubu (`/api/v1/admin/vault/keys*`) bez rekompilace APK. Inference proxy endpointy (`/api/omnis/synthesize-5phases`, `/api/process`, `/api/v3/omnis/process`, `/api/v1/inference/{cascade,vision-ocr,document-extract,dialectic,compare,summarize}`) vynucují `GatekeeperG1G6`, asynchronní 5fázový orchestrátor `await assemble_omnis_cognitive_cycle`, `ConsequenceRiskAnalyzer`, Shannonovu entropii $S < 2.08$ a append-only zápis do `public.zk_audit_ledger`.

---

## 🌟 2. 8D Funkční Matice a Dual-Gate Gatekeeper G1–G6

Každý kognitivní podnět i výstup je deterministicky hodnocen napříč 8 fundamentálními doménami $\vec{V} = [\text{SYS}, \text{ECON}, \text{PSYCH}, \text{ECO}, \text{LAW}, \text{SEC}, \text{PHYS}, \text{SOC}]$ (28 párových interakcí) za použití **harmonického průměru**, takže kritické selhání jediné domény (např. `LAW = 0.08`) není zamaskováno vysokým skóre ostatních dimenzí.

Před vstupem do 8D Matice dopadů i před předáním výstupu uživateli (**Dual-Gate**) procházejí data sekvenční vrstvou **`Gatekeeper G1–G6`** (`GatekeeperG1G6.kt` / `backend/gateway/gatekeeper.py`), která při selhání (`NaN`/`Inf`, nulový vektor, prompt injection, zakázané praktiky EU AI Act Art. 5 nebo překročení entropie $S \ge 2.08$) přeruší zpracování výjimkou **`GatekeeperChainException`**:

1. **G1 (`ISO/IEC 42001 Sec. 8.2`):** Epistemická sanitizace a blokace prompt injection / úniku direktiv.
2. **G2 (`EU AI Act Art. 5`):** Zákaz social scoringu a ověření minimální sémantické hustoty.
3. **G3 (`NIS2 Art. 21` & CSR/AGE):** Prevence kybernetických vektorů a kontrola kauzální cesty `SYS -> LAW`.
4. **G4 (`NIST SP 800-207`):** Ochrana Zero-Trust politiky a redakce PII (`[REDACTED_PII]`, `[REDACTED_KEY]`).
5. **G5 (`AKGE-8D Invariant`):** Kontrola konečnosti (`NaN`/`Inf`), systémového pnutí $\sigma \in [0.0, 0.85)$ a normalizace vah.
6. **G6 (`L2 & Shannon S < 2.08`):** L2 vektorová integrita a kontrola bifurkačního prahu Shannonovy entropie.

---

## 👥 3. Uživatelské role (RBAC) a Mapa 26 navigačních tras (`OmnisTab`)

Aplikace dělí 26 navigačních tras definovaných v `OmnisTab` (`app/src/main/java/com/example/ui/OmnisNavigationState.kt`) striktně podle role:
- **`STANDARD_USER` (`UserTabRouter` — 18 přístupných obrazovek):** `CHAT`, `DASHBOARD` (Kokpit), `NEXUS`, `MULTI_AGENT_DEBATE`, `CORE_TELEMETRY`, `SYNC_LOGS`, `GUIDE`, `GOALS`, `SCENARIOS`, `ARTIFACTS`, `MEMORY`, `ANALYTICS` (8D Radar), `CAUSAL_SIMULATOR`, `DIALECTICS`, `TENSOR_OVERSIGHT`, `SETTINGS`, `PROFILE`, `REPUTATION`. Pokus o přepnutí na admin trasu je bezpečně zablokován v `OmnisViewModel.setTab`.
- **`ADMIN_OPERATOR` (`AdminTabRouter` — všech 26 obrazovek):** Navíc zpřístupňuje 8 exkluzivních operátorských pohledů: `APEX_DASHBOARD`, `ADMIN` (Admin Hub, `AdminDbHealthCard` a Server Vault konzole v `GeminiApiKeyDiagnosticCard`), `NODES`, `MATRIX`, `TELEMETRY`, `TEST_SEMANTIC`, `DEV_PROMPT_LAB` a `PRODUCTION_AUDIT`.

Podrobný popis všech 26 tras, datových toků, Server Vaultu a stavů banneru `ChatStatusBanner` obsahuje **`DOCUMENTATION.md`**.

---

## 🔄 4. Sjednocené CI/CD Pipelines (GitHub Actions)

Duplicitní workflow soubory byly konsolidovány do **2 autoritativních pipelines**:

| Workflow | Účel | Klíčové brány a výstupy |
| :--- | :--- | :--- |
| **`.github/workflows/production-ci-cd.yml`** | Primární QA, bezpečnost a CI release | Python 3.11 (`py_compile`, `ruff`, `bandit`, `radon`, `pre_deletion_gate.sh`, `verify_and_clean_legacy.sh --verify-only`, `pytest --cov-branch >= 80 %`), Detekt + `:app:testDebugUnitTest`, R8 APK/AAB (`SIGNING_STATUS.txt` + `SHA256SUMS.txt`), volitelný SonarCloud (`SONAR_TOKEN`). |
| **`.github/workflows/deploy.yml`** | Tag release & volitelný OCI VM deploy | Validuje `pre_deletion_gate.sh`, `:app:testDebugUnitTest`, sestaví podepsaný/R8 AAB & APK (`OMNIS_BACKEND_URL` výchozí `https://omnisbysuseto.duckdns.org`), publikuje GitHub Release pro tagy `v*.*.*` a při nastavení `OCI_VM_HOST` nasadí stack přes SSH na Oracle Cloud Always Free VM. |

---

## 🚀 5. Příkazy pro sestavení, testování a idempotentní OCI provoz

```bash
# 1. Kontrola syntaxe backendu a Vault/Schema/Legacy parity bran
python3 -m py_compile $(find backend scripts -name "*.py")
./scripts/pre_deletion_gate.sh
./scripts/verify_and_clean_legacy.sh --verify-only

# 2. Plný backend Quality Gate (vyžaduje závislosti z backend/requirements.txt)
PYTHONPATH=. pytest backend/ --cov=backend --cov-branch --cov-report=xml:coverage.xml --cov-fail-under=80
python3 scripts/verify_quality_gate.py --coverage-xml coverage.xml

# 3. Android Unit & Robolectric testy + produkční Release APK/AAB
gradle :app:testDebugUnitTest --no-daemon
./scripts/release_v4_5_0.sh

# 4. Idempotentní aktualizace a nasazení na OCI Always Free VM (PostgreSQL 17 + Server Vault + Caddy)
# Z Windows PowerShellu:
pwsh -File scripts/deploy_oci_ps.ps1
# Přímo na OCI serveru / z Linuxu:
./scripts/deploy_oracle_cloud.sh
./scripts/verify_cutover.sh
```

Podrobný návod krok za krokem pro OCI, DuckDNS, PostgreSQL 17 a Server Vault najdete v **`DEPLOYMENT_FREE_NON_GCP.md`**.

---

## 📦 6. Poznámky k vydání `v4.5.0-GA`

- **Zero-Secret Thin Client & Server Vault:** Klientské API a synchronizační klíče byly z APK kompletně odstraněny (`BuildConfig` ani úložiště telefonu neobsahují žádná tajemství). Veškeré klíče poskytovatelů (`secret_vault`), modely (`model_registry`), systémové prompty (`prompt_policies`) a feature flagy (`runtime_config`) jsou centrálně šifrovány v PostgreSQL 17 pomocí `VAULT_MASTER_KEY` a řízeny ze serveru přes `/api/v1/client-gate`, `/api/v1/config/bootstrap`, `/api/v1/inference/*` a `/api/v1/admin/*`.
- **Opravy logiky a výstupní syntézy:** Sjednocena formule harmonického průměru 8D v `backend/omnis_pipeline.py`, opravena serializace dataclass/Pydantic modelů v `engine.py` a `engine_router.py`, opraveno chybějící `await` u 5fázové orchestrace, odstraněny neexistující ID modelů (`gemini-3.6-flash` / `gemini-3.8-flash`) a sjednocen `OmnisCircuitBreaker` + `ChatStatusBanner`.
- **Idempotentní OCI Update & DB zálohování:** `scripts/deploy_oci_ps.ps1` a `scripts/deploy_oracle_cloud.sh` automaticky zálohují PostgreSQL 17 před migrací, zachovávají stávající `VAULT_MASTER_KEY` a klíče v `secret_vault`, ověřují paritu před/po aktualizaci a testují živé endpointy přes `verify_cutover.sh`.
- **Topologická mapa & `_OMNIS_VAULT/`:** Všechny indexované artefakty ve Vaultu, `00_TOPOLOGY_GRAPH.json` a `00_OMNIS_MASTER_INDEX.md` jsou srovnány na verzi `v4.5.0-GA` (Room `v19`, 26 `OmnisTab` tras, aktuální SHA-256 otisky ověřované přes `pre_deletion_gate.sh`).
- **Android Production Release:** `versionCode = 450`, `versionName = "4.5.0"`, R8 minifikace a shrink resources (`proguard-rules.pro`), volitelný produkční podpis přes `OMNIS_KEYSTORE_BASE64` / `OMNIS_KEYSTORE_FILE`.

### Volitelné GitHub Actions Secrets
- Backend & nasazení: `OMNIS_BACKEND_URL`, `OCI_VM_HOST`, `OCI_VM_USER`, `OCI_SSH_PRIVATE_KEY`, `SONAR_TOKEN`.
- Produkční podpis APK/AAB: `OMNIS_KEYSTORE_BASE64`, `OMNIS_KEYSTORE_PASSWORD`, `OMNIS_KEY_ALIAS`, `OMNIS_KEY_PASSWORD` (při absenci CI označí výstup jako `UNSIGNED_R8_ONLY`).

---

## ✉️ Kontakt & Repozitář
* **GitHub Repository:** [https://github.com/suseto-ui/OMNIS_00](https://github.com/suseto-ui/OMNIS_00)
* **Email:** suseto.servis@gmail.com
