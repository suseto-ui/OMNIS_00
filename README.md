# OMNIS by Suseto (O.M.N.I.S. APEX v4.5.0-GA)

**OMNIS by Suseto** (**O.M.N.I.S. APEX** — Autonomous Polymathic Execution & Invariant Engine) je transdisciplinární kognitivní architektura a exekuční platforma pro Android (Kotlin 2.0 & Jetpack Compose Material 3) integrovaná se sjednoceným open-source Python FastAPI backendem, **PostgreSQL 17** (`pgvector` 64D HNSW + `Apache AGE` kauzální graf + `pgcrypto`), **ElectricSQL 1.8.1** synchronizací a striktním Zero-Fluff výstupním validátorem.

---

## 🏗️ 1. Celková architektura systému a End-to-End zpracování výstupů

```mermaid
graph TD
    UI[Jetpack Compose M3 UI / 26 OmnisTab tras] -->|UDF StateFlow| VM[OmnisViewModel & Anti-Spam]
    VM -->|1. Preflight & Sanitizace| GW[OmnisPromptGateway & OmnisPromptSanitizer]
    GW -->|2. Dual-Gate Input & 64D RAG| G_IN[Gatekeeper G1-G6 + Room v19 SQLCipher]
    G_IN -->|3. Inferenční kaskáda| API[Sovereign Gateway -> KeyPool 1-3 / Offline Room / Lokální syntéza]
    API -->|4. 5-Fázový cyklus & AKGE-8D| AKGE[Harmonický průměr H_w 8D + Autokorekční smyčka σ]
    AKGE -->|5. Dual-Gate Output & RBAC Redakce| VAL[Gatekeeper G1-G6 + UnifiedResponseEvaluator + ZK SHA-256]
    VAL -->|6. Transakční Outbox| DB[Room v19 SQLCipher -> ElectricSQL 1.8.1 / PostgreSQL 17]
```

### Klíčové průchody dat a výstupů
1. **Klientský průchod (Android):** `OmnisViewModel.sendQuery` ověří limity vstupu a volitelný `OmnisPromptGateway` (v režimu `EXPERT`), uloží dotaz do šifrované databáze **Room v19** (`omnis_encrypted_db`) + `omnis_sync_outbox` a předá jej `OmnisGeminiClient.synthesize`. Ten provede sanitizaci (`OmnisPromptSanitizer`), kontrolu `OmnisSemanticCache` a `RefusalLadderEngine`, poté volí online kaskádu (`Sovereign Backend Proxy` → klientský `KeyPool` Slots 1–3 s hlídáním HTTP 429 `Retry-After` `[5, 300]` s v duálních jističích `defense.OmnisCircuitBreaker` i `gateway.OmnisCircuitBreaker`), nebo deterministickou offline syntézu.
2. **Validace, 8D harmonizace a výstup:** Vygenerovaný text projde autokorekční smyčkou `TensorMonitorService`, výpočtem 8D harmonického průměru $H_w = 8 / \sum (1 / \max(s_d, 0.01)) - p_{\sigma}$ (`AkgeTensorKernel`), generováním kryptografického ZK potvrzení (`OmnisConfidenceGate.generateZkCommitment` — `OMNIS-ZK-PROOF||...`) a RBAC filtrací v `UnifiedResponseEvaluator` (běžný uživatel dostává čistý výstup bez surové systémové telemetrie, operátor kompletní forenzní rozpad).
3. **Backendový průchod (FastAPI):** Endpointy `/api/omnis/synthesize-5phases`, `/api/process` a `/api/v1/inference/cascade` vynucují serverový `GatekeeperG1G6`, asynchronní 5fázový orchestrátor `await assemble_omnis_cognitive_cycle` (fáze 1–5 + `phase_5_impact_matrix_and_reflection` s penalizací úzkých hrdel harmonickým průměrem), `ConsequenceRiskAnalyzer`, Shannonovu entropii $S < 2.08$ a append-only zápis do `public.zk_audit_ledger`.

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
- **`ADMIN_OPERATOR` (`AdminTabRouter` — všech 26 obrazovek):** Navíc zpřístupňuje 8 exkluzivních operátorských pohledů: `APEX_DASHBOARD`, `ADMIN` (Admin Hub & `AdminDbHealthCard`), `NODES`, `MATRIX`, `TELEMETRY`, `TEST_SEMANTIC`, `DEV_PROMPT_LAB` a `PRODUCTION_AUDIT`.

Podrobný popis všech 26 tras, datových toků a SOP stavů banneru `ChatStatusBanner` obsahuje **`DOCUMENTATION.md`**.

---

## 🔄 4. Sjednocené CI/CD Pipelines (GitHub Actions)

Ze šesti historicky navrstvených workflow souborů byly duplicitní a nekonzistentní pipelines odstraněny a konsolidovány do **2 autoritativních workflow**:

| Workflow | Účel | Klíčové brány a výstupy |
| :--- | :--- | :--- |
| **`.github/workflows/production-ci-cd.yml`** | Primární QA, bezpečnost a CI release | Python 3.11 (`py_compile`, `ruff`, `bandit`, `radon`, `pre_deletion_gate.sh`, `verify_and_clean_legacy.sh --verify-only`, `pytest --cov-branch >= 80 %`), Detekt + `:app:testDebugUnitTest`, R8 APK/AAB (`SIGNING_STATUS.txt` + `SHA256SUMS.txt`), volitelný SonarCloud (`SONAR_TOKEN`). |
| **`.github/workflows/deploy.yml`** | Tag release & volitelný OCI VM deploy | Validuje `pre_deletion_gate.sh`, `:app:testDebugUnitTest`, sestaví podepsaný/R8 AAB & APK (`OMNIS_BACKEND_URL` výchozí `https://omnisbysuseto.duckdns.org`), publikuje GitHub Release pro tagy `v*.*.*` a při nastavení `OCI_VM_HOST` nasadí stack přes SSH na Oracle Cloud Always Free VM. |

---

## 🚀 5. Příkazy pro sestavení, testování a lokální provoz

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

# 4. Sjednocená produkční infrastruktura (PostgreSQL 17 + ElectricSQL + FastAPI + Caddy)
# Krok za krokem pro nasazení zdarma viz DEPLOYMENT_FREE_NON_GCP.md
docker compose up -d --build
./scripts/verify_cutover.sh
```

---

## 📦 6. Poznámky k vydání `v4.5.0-GA`

- **Opravy logiky a výstupní syntézy:** Sjednocena formule harmonického průměru 8D v `backend/omnis_pipeline.py` (penalizace úzkých hrdel místo aritmetického průměru), opravena serializace dataclass/Pydantic modelů v `engine.py` a `engine_router.py`, opraveno chybějící `await` u asynchronní 5fázové orchestrace v `gemini_service.py` a `engine_router.py`, odstraněny neexistující ID modelů (`gemini-3.6-flash` / `gemini-3.8-flash`) a synchronizován `OmnisCircuitBreaker` + `ChatStatusBanner` mezi `gateway` a `defense` vrstvou.
- **Topologická mapa & `_OMNIS_VAULT/`:** Všechny 7 hlavních artefaktů ve Vaultu, `00_TOPOLOGY_GRAPH.json` a `00_OMNIS_MASTER_INDEX.md` jsou srovnány na verzi `v4.5.0-GA` (Room `v19`, 26 `OmnisTab` tras, aktuální SHA-256 otisky ověřované přes `pre_deletion_gate.sh`).
- **Android Production Release:** `versionCode = 450`, `versionName = "4.5.0"`, R8 minifikace a shrink resources (`proguard-rules.pro`), volitelný produkční podpis přes `OMNIS_KEYSTORE_BASE64` / `OMNIS_KEYSTORE_FILE`.

### Volitelné GitHub Actions Secrets
- Backend & nasazení: `OMNIS_BACKEND_URL`, `OCI_VM_HOST`, `OCI_VM_USER`, `OCI_SSH_PRIVATE_KEY`, `SONAR_TOKEN`.
- Produkční podpis APK/AAB: `OMNIS_KEYSTORE_BASE64`, `OMNIS_KEYSTORE_PASSWORD`, `OMNIS_KEY_ALIAS`, `OMNIS_KEY_PASSWORD` (při absenci CI označí výstup jako `UNSIGNED_R8_ONLY`).

---

## ✉️ Kontakt & Repozitář
* **GitHub Repository:** [https://github.com/suseto-ui/OMNIS_00](https://github.com/suseto-ui/OMNIS_00)
* **Email:** suseto.servis@gmail.com
