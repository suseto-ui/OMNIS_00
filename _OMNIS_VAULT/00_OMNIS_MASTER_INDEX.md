# O.M.N.I.S. v4.5.0-GA Master Index & Driven Dependency Map

- **Verze aplikace / Topologie:** `v4.5.0-GA` (`versionCode = 450`, `applicationId = com.aistudio.omnis.app.bnndfx`)
- **Edge Databáze:** Room **v19** (`omnis_local_db` + `omnis_sync_outbox` + `omnis_local_vectors_64d`, SQLCipher AES-256-CBC)
- **Navigační Mapa (`OmnisTab`):** 26 obrazovek (18 uživatelských v `UserTabRouter` + 8 exkluzivních pro `ADMIN_OPERATOR` v `AdminTabRouter`)
- **Konsolidované CI/CD:** `.github/workflows/production-ci-cd.yml` & `.github/workflows/deploy.yml`

| NODE_ID | Plane / Subsystem | Vault Path | Upstream Triggers | Downstream Dependents | Cross-Domain Couplings (Code/Lex/FinOps) | Status & Integrity |
|---|---|---|---|---|---|---|
| `[NODE-EPI-001]` | Epistemic / Ontology | `_OMNIS_VAULT/01_EPISTEMIC_PLANE/entities_registry.json` | `User Request`, `System Axioms` | `[NODE-SYN-001]`, `[NODE-PRX-001]` | Ontology ↔ GDPR Art.15 ↔ PostgreSQL 17 + Room v19 (`26 routes`) | `ACTIVE` (`SHA256:553e0e323efbe0431134e7f4f008d16955276b7a42de168b44074d08909145e0`) |
| `[NODE-SYN-001]` | Synthetic / SIGMA-OMEGA | `_OMNIS_VAULT/02_SYNTHETIC_PLANE/apex_impact_matrices.json` | `[NODE-EPI-001]` | `[NODE-PRX-001]`, `[ERR-001]` | Red-Team ↔ NIS2 Risk ↔ 8D Harmonic Mean & Inference Cost | `ACTIVE` (`SHA256:cf540bcfac067ddfdf3940a30586a4480843d1979291aea8883a37df25ada250`) |
| `[NODE-PRX-001]` | Praxeological / Code | `_OMNIS_VAULT/03_PRAXEOLOGICAL_PLANE/code_artifacts/OmnisOrchestrator.kt` | `[NODE-SYN-001]` | `[STEP-001]`, `[IMP-001]` | Kotlin Coroutine Mutex ↔ OWASP ↔ Latency | `REMEDIATED` (`SHA256:a424697851cb0d3d31fce437e8901816793567b5443df94c4652c4a9a85f882d`) |
| `[ERR-001]` | Audit / Defect | `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/defect_registry.md` | `[NODE-SYN-001]` | `[FIX-001]` | Concurrency, Pipeline Async/Harmonic & CI/CD Parity ↔ ISO 27001 ↔ Zero-Defect Gate | `RESOLVED` (`SHA256:57518fa47c46b5627a476013afc4ca89fda00d8b412acf04dda579df1312908f`) |
| `[FIX-001]` | Remediation / Blueprint | `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/remediation_blueprints.md` | `[ERR-001]` | `[IMP-001]` | Advisory Lock + PG17 Unified Schema + Room v19 SQLCipher ↔ GDPR Art.32 | `DEFINITIVE_LOCKED` (`SHA256:4e77971953de108d195230aa111a81ce38fbbac60a84ecc094156fa3c1ba759a`) |
| `[IMP-001]` | Verification / Matrix | `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/impact_verifications.md` | `[FIX-001]` | `[STEP-001]` | Coverage Gate >= 80% + 8D Harmonic + Q_omnis ↔ NIS2 Audit ↔ $0/mo OSS TCO | `VERIFIED` (`SHA256:b924e1db2535ac35cd46aa36726af601e6eec377729068a4001065ddef3a8d55`) |
| `[STEP-001]` | Roadmap / Execution | `_OMNIS_VAULT/04_AUDIT_AND_REMEDIATION/execution_roadmap.md` | `[IMP-001]` | System Deployment | CI/CD (`production-ci-cd.yml` & `deploy.yml`) ↔ Integrity Gate ↔ Sovereign Deploy | `VERIFIED_READY` (`SHA256:f236ce7713b7e38742afb5722f0739cb24d38f373b1255323ccd5f0040099baa`) |
