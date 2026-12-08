# `[FIX-001]` O.M.N.I.S. Definitivní Návrhy Náprav (Remediation Blueprints)

Tento dokument definuje uzamčené produkční vzory (`DEFINITIVE_LOCKED`) odstraňující zjištěné defekty `ERR-001` až `ERR-012`.

## 1. Kryptografická serializace a imunita `zk_audit_ledger` (`FIX-001`)
- **Zámek zápisu:** Každý `INSERT` do `public.zk_audit_ledger` spouští `BEFORE INSERT` trigger `trg_zk_audit_ledger_before_insert`, který získá transakční poradní zámek `pg_advisory_xact_lock(hashtext('omnis_zk_audit_ledger_chain_lock'))`.
- **Neměnnost:** Triggery `trg_zk_audit_ledger_immutable` (`BEFORE UPDATE OR DELETE`) a `trg_zk_audit_ledger_no_truncate` (`BEFORE TRUNCATE`) vyvolávají výjimku `ERRCODE = '42501'` (`SECURITY_VIOLATION`) i pro superuživatele.
- **Role:** Zápisová služba backendu používá `AUDIT_DATABASE_URL` s rolí `omnis_audit_append` (`INSERT, SELECT` pouze nad `zk_audit_ledger`).

## 2. Sjednocená perzistence PostgreSQL 17 + ElectricSQL + Room v19 (`FIX-002`)
- **Jediný zdroj pravdy:** `backend/db/init.sql` a `backend/models.py` kombinují rozšíření `vector`, `age`, `pgcrypto`, relační i Server Vault tabulky (`rag_memory_64d`, `tensor_states_8d`, `messages`, `goals`, `rag_fragments`, `causal_nodes`, `causal_edges`, `retraction_watch_blacklist`, `users`, `user_profiles`, `conversations`, `secret_vault`, `runtime_config`, `model_registry`, `prompt_policies`), graf Apache AGE `omnis_causal_graph`, RLS politiky a replikaci `electric_publication_default`.
- **WAL ochrana:** `docker-compose.yml` vynucuje `-c max_slot_wal_keep_size=2GB` proti zaplnění disku při výpadku mobilních klientů.
- **Lokální Android šifrování:** `OmnisDatabase` (Room **v19**) šifruje lokální databázové stránky přes `SQLCipher` AES-256-CBC s klíčem v `Android Keystore` (`DatabasePassphraseProvider`), ukládá L2-normalizované 64D embeddingy do `omnis_local_vectors_64d` (`MIGRATION_18_19`) a změny zapisuje do `omnis_sync_outbox`.

## 3. Lock-free Apache AGE -> CSR výměna & Harmonická 8D Synergika (`FIX-003`)
- `AgeCausalGraphRepository` kompiluje neměnný `CsrGraphSnapshot` (`frozen=True`) a při události `LISTEN omnis_graph_invalidated` provede atomickou výměnu reference bez blokování čtecích vláken brány G3 (`Do-Calculus`).
- Android `AkgeTensorKernel` i backendový `backend/omnis_pipeline.py` (`phase_5_impact_matrix_and_reflection`) používají shodný clamped vážený harmonický průměr $H_w$, asynchronní Pydantic v2 serializaci (`model_dump()`) a plně `await`-ovaný `assemble_omnis_cognitive_cycle`.

## 4. Reprodukovatelný build a konsolidované CI/CD závory (`FIX-004`)
- `gradle/libs.versions.toml` zůstává striktně v kořenovém adresáři `gradle/`, Gradle `:app:testDebugUnitTest` izoluje Robolectric JVM přes `forkEvery = 12`.
- Konsolidované GitHub Actions workflow `.github/workflows/production-ci-cd.yml` a `.github/workflows/deploy.yml` (s výchozí URL `https://omnisbysuseto.duckdns.org`) nahradily původních 6 roztříštěných pipeline souborů.

## 5. Zero-Secret Thin Client, Server Vault & Idempotentní OCI Nasazení (`FIX-005`)
- **Zero-Secret klient:** Android APK neobsahuje žádné LLM ani synchronizační klíče (`BuildConfig.GEMINI_API_KEY` a `OMNIS_SYNC_API_KEY` jsou prázdné; `OmnisGeminiClient.KeyPool` při startu maže historické sloty). Před přihlášením čte `GET /api/v1/client-gate`, po přihlášení hydratuje `GET /api/v1/config/bootstrap` a všechny dotazy (text, Vision OCR, dokumenty, dialektika) posílá přes JWT proxy `/api/v1/inference/*`.
- **Server Vault (`secret_vault`):** Všechny API klíče jsou obálkově šifrovány na serveru pomocí `VAULT_MASTER_KEY` a spravovány živě v Admin Hubu (`/api/v1/admin/vault/keys*`).
- **Idempotentní OCI Update:** `scripts/deploy_oci_ps.ps1` (Windows PowerShell) a `scripts/deploy_oracle_cloud.sh` (Linux) před aktualizací pořídí `pg_dump` zálohu PostgreSQL 17, zachovají `VAULT_MASTER_KEY` a klíče v `secret_vault`, ověří schémata a otestují endpointy přes `scripts/verify_cutover.sh`.
