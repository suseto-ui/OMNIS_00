# `[IMP-001]` Verifikace Dopadů, Quality Gate & FinOps Matice

## 1. Metrika Kvality a Testovací Brána ($Q_{\text{omnis}}$ & SonarQube Formula)
- **Vzorec kombinovaného pokrytí:**
  $$\text{Coverage} = \frac{CT + CF + LC}{2 \cdot B + EL} \ge 80.0\%$$
  Ověřováno skriptem `scripts/verify_quality_gate.py` nad Cobertura XML výstupem (`coverage.xml`) v `.github/workflows/production-ci-cd.yml`.
- **Cyklomatická složitost:** Maximum $\le 15$ na metodu (ověřováno nástrojem `radon cc` v CI).
- **8D Harmonická matice & $Q_{\text{omnis}}$:** Kompozitní index využívá clamped harmonický průměr $H_w = 8 / \sum (1/\max(0.01, s_d)) - p_{\sigma}$ (citlivost na úzké hrdlo v jediné doméně) v `AkgeTensorKernel.kt` i `backend/omnis_pipeline.py`; cílový práh $Q_{\text{omnis}} \ge 0.90$ při horním sanity capu entropie $S < 2.08$ natů (nad $\ln(8) \approx 2.07944$).

## 2. Normativní Pokrytí (Compliance Verification)
| Standard / Nařízení | Implementovaný Mechanismus | Soubor / Důkaz |
|---|---|---|
| **GDPR čl. 15 a 32** | SQLCipher AES-256-CBC, RLS `omnis.current_user_id`, PII redakce | `OmnisDatabase.kt`, `backend/db/init.sql`, `backend/security/sanitizer.py` |
| **NIS2 čl. 21** | Neměnný SHA-256 `zk_audit_ledger`, least-privilege DB role | `backend/security/zk_ledger_service.py`, `backend/db/init.sql` |
| **EU AI Act** | 6-bránový Refusal Ladder G1–G6, blokace Social Scoring, C2PA provenance | `backend/audit_router.py`, `backend/routers/inference.py`, `AiActTransparencyTest.kt` |
| **NIST SP 800-207** | Zero-Trust ověření každého požadavku (JWT / RBAC / Server Vault `VAULT_MASTER_KEY`) | `backend/security/gateway_guard.py`, `backend/auth_router.py`, `backend/vault_config_service.py` |
| **Google Play Policy** | Nulová nebezpečná oprávnění úložiště, Photo Picker, bez DCL (`.dex`/`.so`/`.jar`) | `HybridInferenceOrchestrator.kt`, `AndroidManifest.xml` |

## 3. FinOps & TCO Bilance ($0/měsíc Sovereign OSS vs Cloud)
| Vrstva | Odpojené Cloud Služby | Cílová OSS Architektura (`v4.5.0-GA`) | Měsíční Náklad (TCO) |
|---|---|---|---|
| **Relační + Vektorová DB + Vault** | Cloud SQL + Cloud Firestore + Secret Manager | PostgreSQL 17 + `pgvector` HNSW 64D + šifrovaný `secret_vault` | **0 USD** (Self-hosted / OCI Always Free) |
| **Znalostní graf** | Externí Graph DB | Apache AGE (`omnis_causal_graph`) v témže PG17 | **0 USD** |
| **Realtime PG17 & Outbox Sync** | Firestore Listeners + Cloud Functions | ElectricSQL 1.8.1 + Room v19 Outbox (`omnis_sync_outbox`) | **0 USD** |
| **Zero-Secret AI Proxy Kaskáda** | Klientské klíče v APK / placené API | Serverový `secret_vault` -> Groq / Gemini / OpenRouter Free Tier kaskáda | **0 USD** (v rámci Free Tier limitů) |
