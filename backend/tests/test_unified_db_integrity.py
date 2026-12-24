"""
O.M.N.I.S. APEX v4.5 - Unified Database & Architecture Integrity Test Suite
Validates:
1. PostgreSQL 17 Extensions (vector, age, pgcrypto), causal tables, retraction_watch_blacklist & `omnis_causal_graph`.
2. Schema & Conversion Parity (Tables, Indexes, RLS Policies, Roles).
3. ZK Audit Ledger Immutability (Append-only SHA-256 chain, block UPDATE/DELETE/TRUNCATE).
4. ElectricSQL Sync & SQLite / SQLCipher edge migration readiness.
5. Docker Compose WAL limits & healthchecks, requirements alignment, CI workflow & _OMNIS_VAULT SHA-256 integrity.
"""

from __future__ import annotations

import hashlib
import json
import sqlite3
import unittest
from pathlib import Path


class TestUnifiedDatabaseIntegrity(unittest.TestCase):
    ROOT = Path(__file__).resolve().parents[2]

    def test_01_init_sql_schema_invariants(self):
        """Ověří, že init.sql obsahuje všechna povinná rozšíření, tabulky, triggery a RLS politiky."""
        init_sql_path = self.ROOT / "backend" / "db" / "init.sql"
        self.assertTrue(init_sql_path.exists(), "backend/db/init.sql musí existovat.")
        sql_content = init_sql_path.read_text(encoding="utf-8")

        # Extensions & roles
        self.assertIn("CREATE EXTENSION IF NOT EXISTS vector;", sql_content)
        self.assertIn("CREATE EXTENSION IF NOT EXISTS age;", sql_content)
        self.assertIn("CREATE EXTENSION IF NOT EXISTS pgcrypto;", sql_content)
        self.assertIn("omnis_app_rw", sql_content)
        self.assertIn("omnis_audit_append", sql_content)
        self.assertIn("omnis_sync_repl", sql_content)

        # Tables & HNSW
        self.assertIn("public.rag_memory_64d", sql_content)
        self.assertIn("vector_cosine_ops", sql_content)
        self.assertIn("public.tensor_states_8d", sql_content)
        self.assertIn("public.messages", sql_content)
        self.assertIn("public.goals", sql_content)
        self.assertIn("public.rag_fragments", sql_content)
        self.assertIn("public.causal_nodes", sql_content)
        self.assertIn("public.causal_edges", sql_content)
        self.assertIn("public.retraction_watch_blacklist", sql_content)
        self.assertIn("public.zk_audit_ledger", sql_content)

        # ZK Audit Ledger Immutability triggers
        self.assertIn("trg_zk_audit_ledger_before_insert", sql_content)
        self.assertIn("trg_zk_audit_ledger_immutable", sql_content)
        self.assertIn("trg_zk_audit_ledger_no_truncate", sql_content)
        self.assertIn("pg_advisory_xact_lock", sql_content)

        # Apache AGE graph
        self.assertIn("ag_catalog.create_graph('omnis_causal_graph')", sql_content)

        # ElectricSQL RLS & Replication
        self.assertIn("ENABLE ROW LEVEL SECURITY", sql_content)
        self.assertIn("REPLICA IDENTITY FULL", sql_content)
        self.assertIn("electric_publication_default", sql_content)
        self.assertNotIn("FOR ALL TABLES", sql_content.upper())
        pub_block = sql_content.split("electric_publication_default", 1)[1].split("$$;", 1)[0]
        self.assertNotIn("secret_vault", pub_block)
        self.assertNotIn("zk_audit_ledger", pub_block)
        self.assertNotIn("TO omnis_app_rw, omnis_sync_repl", sql_content)
        self.assertIn("ALTER TABLE public.zk_audit_ledger OWNER TO postgres;", sql_content)

        role_sh = (self.ROOT / "backend" / "db" / "02-apply-role-passwords.sh").read_text(encoding="utf-8")
        self.assertIn(r"\getenv pw", role_sh)
        self.assertNotIn("TO omnis_app_rw, omnis_sync_repl", role_sh)
        self.assertIn("ALTER PUBLICATION electric_publication_default OWNER TO omnis_sync_repl;", role_sh)
        self.assertIn("ALTER TABLE public.zk_audit_ledger OWNER TO postgres;", role_sh)

    def test_02_sqlite_edge_immutability_and_vec0(self):
        """Ověří lokální SQLite/SQLCipher emulaci s append-only triggerovou ochranou."""
        conn = sqlite3.connect(":memory:")
        try:
            conn.execute("""
                CREATE TABLE zk_audit_ledger (
                    seq_id INTEGER PRIMARY KEY AUTOINCREMENT,
                    prev_hash TEXT NOT NULL,
                    commitment_hash TEXT NOT NULL UNIQUE
                );
            """)
            conn.execute("""
                CREATE TRIGGER trg_zk_no_update BEFORE UPDATE ON zk_audit_ledger
                BEGIN SELECT RAISE(ABORT, 'IMMUTABILITY_VIOLATION'); END;
            """)
            conn.execute("""
                CREATE TRIGGER trg_zk_no_delete BEFORE DELETE ON zk_audit_ledger
                BEGIN SELECT RAISE(ABORT, 'IMMUTABILITY_VIOLATION'); END;
            """)

            conn.execute("INSERT INTO zk_audit_ledger (prev_hash, commitment_hash) VALUES ('GENESIS', 'hash_001')")

            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("UPDATE zk_audit_ledger SET commitment_hash = 'hacked' WHERE seq_id = 1")

            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("DELETE FROM zk_audit_ledger WHERE seq_id = 1")

            row = conn.execute("SELECT commitment_hash FROM zk_audit_ledger WHERE seq_id = 1").fetchone()
            self.assertEqual(row[0], "hash_001")
        finally:
            conn.close()

    def test_03_docker_compose_and_requirements(self):
        """Ověří docker-compose.yml, oba requirements.txt i CI workflow bez mrtvých odkazů."""
        dc_path = self.ROOT / "docker-compose.yml"
        self.assertTrue(dc_path.exists())
        dc_text = dc_path.read_text(encoding="utf-8")
        self.assertIn("omnis_pg17", dc_text)
        self.assertIn("electricsql/electric", dc_text)
        self.assertIn("shared_preload_libraries=age", dc_text)
        self.assertIn("wal_level=logical", dc_text)
        self.assertIn("max_slot_wal_keep_size=2GB", dc_text)
        self.assertIn("./backend/db/init.sql:/docker-entrypoint-initdb.d/01-init.sql:ro", dc_text)
        # Electric must define its own healthcheck because backend depends_on service_healthy
        electric_block = dc_text.split("electric:", 1)[1].split("backend:", 1)[0]
        self.assertIn("healthcheck:", electric_block)

        for req_rel in ("requirements.txt", "backend/requirements.txt"):
            req_path = self.ROOT / req_rel
            self.assertTrue(req_path.exists(), f"{req_rel} musí existovat.")
            req_text = req_path.read_text(encoding="utf-8")
            for required_pkg in ("sqlalchemy[asyncio]", "asyncpg", "pgvector", "greenlet"):
                self.assertIn(required_pkg, req_text, f"{req_rel} musí obsahovat {required_pkg}")
            for banned_pkg in ("google-cloud-firestore", "firebase-admin", "google-cloud-secret-manager"):
                self.assertNotIn(banned_pkg, req_text, f"{req_rel} nesmí obsahovat {banned_pkg}")

        prod_ci_path = self.ROOT / ".github" / "workflows" / "production-ci-cd.yml"
        deploy_ci_path = self.ROOT / ".github" / "workflows" / "deploy.yml"
        self.assertTrue(prod_ci_path.exists(), "production-ci-cd.yml musí existovat.")
        self.assertTrue(deploy_ci_path.exists(), "deploy.yml musí existovat.")

        prod_ci_text = prod_ci_path.read_text(encoding="utf-8")
        deploy_ci_text = deploy_ci_path.read_text(encoding="utf-8")
        self.assertNotIn("firestore.test.js", prod_ci_text)
        self.assertIn("pre_deletion_gate.sh", prod_ci_text)
        self.assertIn("https://omnisbysuseto.duckdns.org", deploy_ci_text)

        for legacy_wf in ("omnis-ci.yml", "omnis-zero-cost-ci.yml", "quality-gate.yml", "build-apk.yml"):
            self.assertFalse(
                (self.ROOT / ".github" / "workflows" / legacy_wf).exists(),
                f"Zastaralý duplicitní workflow {legacy_wf} má být konsolidován a odstraněn.",
            )

    def test_04_omnis_vault_index_and_sha256_integrity(self):
        """Ověří, že všech 7 uzlů v _OMNIS_VAULT existuje a má platný SHA-256 otisk."""
        topo_path = self.ROOT / "_OMNIS_VAULT" / "00_TOPOLOGY_GRAPH.json"
        master_index_path = self.ROOT / "_OMNIS_VAULT" / "00_OMNIS_MASTER_INDEX.md"
        self.assertTrue(topo_path.exists(), "Chybí _OMNIS_VAULT/00_TOPOLOGY_GRAPH.json")
        self.assertTrue(master_index_path.exists(), "Chybí _OMNIS_VAULT/00_OMNIS_MASTER_INDEX.md")

        topo = json.loads(topo_path.read_text(encoding="utf-8"))
        master_text = master_index_path.read_text(encoding="utf-8")
        nodes = topo.get("nodes", [])
        self.assertGreaterEqual(len(nodes), 7)

        for node in nodes:
            vault_file = self.ROOT / node["vault_path"]
            self.assertTrue(vault_file.exists(), f"Chybí indexovaný Vault soubor: {node['vault_path']}")
            actual_hash = hashlib.sha256(vault_file.read_bytes()).hexdigest()
            self.assertEqual(
                actual_hash,
                node["integrity_hash"],
                f"SHA-256 nesouhlasí v 00_TOPOLOGY_GRAPH.json pro {node['vault_path']}",
            )
            self.assertIn(
                f"SHA256:{actual_hash}",
                master_text,
                f"SHA-256 otisk pro {node['node_id']} chybí nebo nesouhlasí v 00_OMNIS_MASTER_INDEX.md",
            )

    def test_05_env_example_compose_and_config_parity(self):
        """Ověří 100% paritu proměnných mezi .env.example, docker-compose.yml a backend/config.py."""
        import ast
        import re

        env_text = (self.ROOT / ".env.example").read_text(encoding="utf-8")
        dc_text = (self.ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        config_text = (self.ROOT / "backend" / "config.py").read_text(encoding="utf-8")

        env_vars = {
            line.split("=", 1)[0].strip()
            for line in env_text.splitlines()
            if line.strip() and not line.strip().startswith("#") and "=" in line
        }

        tree = ast.parse(config_text)
        settings_fields = set()
        for node in ast.walk(tree):
            if isinstance(node, ast.ClassDef) and node.name == "OmnisSettings":
                for item in node.body:
                    if isinstance(item, ast.AnnAssign) and isinstance(item.target, ast.Name):
                        if item.target.id.isupper():
                            settings_fields.add(item.target.id)

        # Každé pole v OmnisSettings (kromě interního aliasu GEMINI_API_KEYS pokud existují jednotlivé klíče) musí být v .env.example
        missing_in_env = sorted(settings_fields - env_vars)
        self.assertEqual(missing_in_env, [], f"Proměnné z OmnisSettings chybí v .env.example: {missing_in_env}")

        # Každá proměnná služby backend v docker-compose.yml nesmí chybět v .env.example
        backend_block = dc_text.split("backend:", 1)[1].split("caddy:", 1)[0]
        dc_backend_vars = set(re.findall(r"\$\{([A-Z0-9_]+)(?::[?-][^}]*)?\}", backend_block))
        missing_dc_in_env = sorted(dc_backend_vars - env_vars)
        self.assertEqual(
            missing_dc_in_env,
            [],
            f"Proměnné z docker-compose.yml (backend) chybí v .env.example: {missing_dc_in_env}",
        )

        # Všechna runtime nastavení rychlostních limitů a DB SSL musejí být předána do kontejneru backend
        required_compose_vars = {
            "DB_SSL_CA",
            "DB_SSL_ALLOW_SELF_SIGNED",
            "GEMINI_MODEL",
            "GEMINI_EMBEDDING_MODEL",
            "OMNIS_USER_SECRET_HASHES",
            "OMNIS_AUDITOR_SECRET_HASHES",
            "OMNIS_XOR_KEY",
            "ALEMBIC_RUN_MIGRATIONS",
            "MAX_UPLOAD_DECODED_BYTES",
            "INFERENCE_TIMEOUT_SECONDS",
            "RATE_LIMIT_REQUESTS_PER_MINUTE",
            "RATE_LIMIT_IP_REQUESTS_PER_MINUTE",
            "RATE_LIMIT_DAILY_TOKENS",
            "RATE_LIMIT_DAILY_REQUESTS",
            "RATE_LIMIT_DAILY_COST_USD",
        }
        self.assertTrue(
            required_compose_vars.issubset(dc_backend_vars),
            f"V docker-compose.yml backend.environment chybí: {sorted(required_compose_vars - dc_backend_vars)}",
        )

    def test_06_orm_init_sql_alembic_and_android_parity(self):
        """Ověří shodu sloupců, UUID typů, telemetry polí a kanonických tabulek napříč ORM, SQL, Alembic a Kotlinem."""
        models_text = (self.ROOT / "backend" / "models.py").read_text(encoding="utf-8")
        init_sql_text = (self.ROOT / "backend" / "db" / "init.sql").read_text(encoding="utf-8")
        alembic_0001 = (self.ROOT / "alembic" / "versions" / "0001_initial_schema.py").read_text(encoding="utf-8")
        alembic_0002 = (self.ROOT / "alembic" / "versions" / "0002_schema_variable_parity.py").read_text(encoding="utf-8")
        schemas_base = (self.ROOT / "backend" / "schemas" / "base.py").read_text(encoding="utf-8")
        sync_gw = (self.ROOT / "backend" / "sync_gateway.py").read_text(encoding="utf-8")
        pgvec_kt = (
            self.ROOT / "app" / "src" / "main" / "java" / "com" / "example" / "data" / "sync" / "PostgresPgVectorEngine.kt"
        ).read_text(encoding="utf-8")
        cloud_sql_kt = (
            self.ROOT / "app" / "src" / "main" / "java" / "com" / "example" / "data" / "CloudSqlSyncManager.kt"
        ).read_text(encoding="utf-8")
        gw_kt = (
            self.ROOT / "app" / "src" / "main" / "java" / "com" / "example" / "data" / "sync" / "OmnisApiGatewayClient.kt"
        ).read_text(encoding="utf-8")
        sync_mgr_kt = (
            self.ROOT / "app" / "src" / "main" / "java" / "com" / "example" / "data" / "OmnisSyncManager.kt"
        ).read_text(encoding="utf-8")

        # 1. Žádné duplicitní třídy Sync*Item v sync_gateway.py
        for dup in ("class SyncMessageItem", "class SyncMemoryItem", "class SyncTelemetryItem"):
            self.assertNotIn(dup, sync_gw, f"Duplicitní {dup} musí zůstat pouze v backend/schemas/base.py")

        # 2. Všech 9 mobilních telemetrických/kvalitativních sloupců sjednoceno v ORM, Pydantic, Alembic 0002, Android Gateway & CloudSqlSyncManager
        telemetry_cols = (
            "q_omnis_index",
            "quality_tier",
            "confidence_score",
            "reliability_status",
            "is_glitch_triggered",
            "topological_diagnostic",
            "audit_commitment_hash",
            "proof_of_necessity",
            "suggested_clarifications",
        )
        for col in telemetry_cols:
            self.assertIn(col, models_text, f"Chybí {col} v backend/models.py")
            self.assertIn(col, schemas_base, f"Chybí {col} v backend/schemas/base.py")
            self.assertIn(col, alembic_0002, f"Chybí {col} v alembic 0002")
            self.assertIn(col, cloud_sql_kt, f"Chybí {col} v CloudSqlSyncManager.kt")
            self.assertIn(col, gw_kt, f"Chybí {col} v OmnisApiGatewayClient.kt")

        # 3. Parita tabulky messages (init.sql + ORM + Alembic 0001/0002) a VARCHAR(64) v zk_audit_ledger
        import re as _re
        for col in ("conversation_id", "user_id", "cognitive_thoughts", "cognitive_process", "timestamp_ms"):
            self.assertIn(col, init_sql_text, f"Chybí {col} v init.sql")
            self.assertIn(col, models_text, f"Chybí {col} v backend/models.py")
        self.assertIsNone(_re.search(r"\bCHAR\(64\)", init_sql_text))
        self.assertIn("ix_messages_conversation_id", alembic_0002)
        self.assertIn("pg_uuid_type", alembic_0001)

        # 4. Android PostgresPgVectorEngine míří na kanonickou tabulku public.rag_memory_64d & vector(64)
        self.assertIn("public.rag_memory_64d", pgvec_kt)
        self.assertIn("vector(64)", pgvec_kt)
        self.assertNotIn("omnis_memory_embeddings", pgvec_kt)

        # 5. Android OmnisSyncManager používá kanonický snake_case klíč ontology_domain
        self.assertIn('"ontology_domain"', sync_mgr_kt)
        self.assertNotIn('"ontologyDomain"', sync_mgr_kt)

    def test_07_rls_grants_and_etl_hygiene(self):
        """Ověří PG17 RLS kontext v routerech, oprávnění init-omnis-db.sql, delegaci db_engine a čistotu skriptů."""
        init_alt = (self.ROOT / "backend" / "db" / "init-omnis-db.sql").read_text(encoding="utf-8")
        self.assertIn("public.rag_memory_64d", init_alt)
        self.assertNotIn("rag_embeddings_64d", init_alt)
        init_alt_sql_only = "\n".join(
            line for line in init_alt.splitlines() if not line.lstrip().startswith("--")
        )
        self.assertNotIn("FOR ALL TABLES", init_alt_sql_only.upper())
        self.assertIn("GRANT USAGE ON SCHEMA ag_catalog TO omnis_app_rw;", init_alt)
        self.assertIn("GRANT USAGE ON SCHEMA public TO omnis_audit_append;", init_alt)

        alembic_0002 = (self.ROOT / "alembic" / "versions" / "0002_schema_variable_parity.py").read_text(encoding="utf-8")
        self.assertIn("timestamp without time zone", alembic_0002)
        version_files = sorted(
            p.name for p in (self.ROOT / "alembic" / "versions").glob("*.py") if not p.name.startswith("__")
        )
        self.assertEqual(
            version_files,
            [
                "0001_initial_schema.py",
                "0002_schema_variable_parity.py",
                "0003_vault_telemetry_and_slot_aliases.py",
                "0004_iam_users_sessions_quotas.py",
                "0005_orthogonal_8d_weights_and_deep_dive.py",
                "0006_rate_limit_and_breaker.py",
                "0007_dual_space_hybrid_rag.py",
            ],
        )

        ingest_py = (self.ROOT / "scripts" / "ingest_open_data.py").read_text(encoding="utf-8")
        migrate_py = (self.ROOT / "scripts" / "migrate_and_verify_db.py").read_text(encoding="utf-8")
        self.assertNotIn("SecureAppRwPassword", ingest_py)
        self.assertNotIn("postgres:postgres", migrate_py)
        self.assertIn("omnis.current_role", ingest_py)
        self.assertIn("omnis.current_user_id", ingest_py)

        for rel in (
            "backend/main.py",
            "backend/cognitive.py",
            "backend/autopoiesis.py",
            "backend/audit_router.py",
            "backend/memory.py",
        ):
            src = (self.ROOT / rel).read_text(encoding="utf-8")
            self.assertIn("set_pg_rls_context", src, f"{rel} musí nastavovat PostgreSQL RLS kontext.")

        db_engine_py = (self.ROOT / "backend" / "app" / "db_engine.py").read_text(encoding="utf-8")
        self.assertIn("ZkAuditLedgerService.append_entry", db_engine_py)
        self.assertNotIn("encode(gen_random_bytes(8), 'hex')", db_engine_py)

        vault_svc_py = (self.ROOT / "backend" / "vault_config_service.py").read_text(encoding="utf-8")
        self.assertIn("_is_missing_or_placeholder", vault_svc_py)

        sync_gw_py = (self.ROOT / "backend" / "sync_gateway.py").read_text(encoding="utf-8")
        self.assertIn("__all__", sync_gw_py)

    def test_08_sqlite_foreign_keys_cascade_and_rollback(self):
        """Živý SQLite (:memory:) test s PRAGMA foreign_keys=ON pro cizí klíče, kaskádové mazání a rollback transakce."""
        models_py = (self.ROOT / "backend" / "models.py").read_text(encoding="utf-8")
        db_py = (self.ROOT / "backend" / "database.py").read_text(encoding="utf-8")
        self.assertIn('ForeignKey("messages.id", ondelete="CASCADE")', models_py)
        self.assertIn('ForeignKey("conversations.id", ondelete="CASCADE")', models_py)
        self.assertIn("PRAGMA foreign_keys=ON;", db_py)

        conn = sqlite3.connect(":memory:")
        try:
            conn.execute("PRAGMA foreign_keys=ON;")
            fk_enabled = conn.execute("PRAGMA foreign_keys;").fetchone()[0]
            self.assertEqual(fk_enabled, 1, "PRAGMA foreign_keys musí být zapnuto (= 1).")

            conn.executescript(
                """
                CREATE TABLE users (
                    id TEXT PRIMARY KEY,
                    username TEXT NOT NULL UNIQUE,
                    email TEXT NOT NULL UNIQUE
                );
                CREATE TABLE user_profiles (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
                    bio TEXT
                );
                CREATE TABLE conversations (
                    id TEXT PRIMARY KEY,
                    user_id TEXT REFERENCES users(id) ON DELETE CASCADE,
                    title TEXT NOT NULL
                );
                CREATE TABLE messages (
                    id TEXT PRIMARY KEY,
                    conversation_id TEXT REFERENCES conversations(id) ON DELETE CASCADE,
                    user_id TEXT NOT NULL,
                    role TEXT NOT NULL,
                    content TEXT NOT NULL
                );
                CREATE TABLE impact_matrix_metrics (
                    id TEXT PRIMARY KEY,
                    message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
                    composite_score REAL DEFAULT 0.0
                );
                CREATE TABLE vector_memories (
                    id TEXT PRIMARY KEY,
                    conversation_id TEXT REFERENCES conversations(id) ON DELETE CASCADE,
                    content TEXT NOT NULL
                );
                CREATE TABLE causal_nodes (
                    code TEXT PRIMARY KEY,
                    label TEXT NOT NULL
                );
                CREATE TABLE causal_edges (
                    id TEXT PRIMARY KEY,
                    source_code TEXT NOT NULL REFERENCES causal_nodes(code) ON DELETE CASCADE,
                    target_code TEXT NOT NULL REFERENCES causal_nodes(code) ON DELETE CASCADE
                );
                """
            )

            # 1. Porušení cizího klíče u všech vazebných tabulek
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("INSERT INTO user_profiles (id, user_id, bio) VALUES ('p1', 'missing-user', 'orphan')")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("INSERT INTO messages (id, conversation_id, user_id, role, content) VALUES ('m1', 'missing-conv', 'u1', 'user', 'hi')")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("INSERT INTO impact_matrix_metrics (id, message_id, conversation_id, composite_score) VALUES ('im1', 'missing-msg', 'missing-conv', 0.5)")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("INSERT INTO vector_memories (id, conversation_id, content) VALUES ('vm1', 'missing-conv', 'orphan')")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("INSERT INTO causal_edges (id, source_code, target_code) VALUES ('ce1', 'MISSING', 'SYS')")

            # 2. Atomický rollback transakce při selhání cizího klíče v polovině dávky
            conn.isolation_level = None
            conn.execute("BEGIN;")
            try:
                conn.execute("INSERT INTO users (id, username, email) VALUES ('u-rollback', 'rb_user', 'rb@omnis.local')")
                conn.execute("INSERT INTO conversations (id, user_id, title) VALUES ('c-rollback', 'u-rollback', 'Temp')")
                # Záměrné porušení FK musí vyvolat IntegrityError a následný ROLLBACK smazat i u-rollback/c-rollback
                conn.execute("INSERT INTO messages (id, conversation_id, user_id, role, content) VALUES ('m-fail', 'missing-conv', 'u-rollback', 'user', 'bad')")
                conn.execute("COMMIT;")
                self.fail("Očekáváno selhání cizího klíče při vložení sirotčí zprávy.")
            except sqlite3.IntegrityError:
                conn.execute("ROLLBACK;")

            self.assertIsNone(
                conn.execute("SELECT id FROM users WHERE id = 'u-rollback'").fetchone(),
                "ROLLBACK musí vrátit i dříve vloženého rodiče v téže transakci.",
            )
            self.assertIsNone(
                conn.execute("SELECT id FROM conversations WHERE id = 'c-rollback'").fetchone(),
                "ROLLBACK musí odstranit necommitnutou konverzaci.",
            )

            # 3. Platný graf dat a kaskádové mazání (ON DELETE CASCADE)
            conn.execute("BEGIN;")
            conn.execute("INSERT INTO users (id, username, email) VALUES ('u1', 'alice', 'alice@omnis.local')")
            conn.execute("INSERT INTO user_profiles (id, user_id, bio) VALUES ('p1', 'u1', 'Architect')")
            conn.execute("INSERT INTO conversations (id, user_id, title) VALUES ('c1', 'u1', 'Main')")
            conn.execute("INSERT INTO messages (id, conversation_id, user_id, role, content) VALUES ('m1', 'c1', 'u1', 'assistant', 'OK')")
            conn.execute("INSERT INTO impact_matrix_metrics (id, message_id, conversation_id, composite_score) VALUES ('im1', 'm1', 'c1', 0.9)")
            conn.execute("INSERT INTO vector_memories (id, conversation_id, content) VALUES ('vm1', 'c1', 'Memory')")
            conn.execute("COMMIT;")

            conn.execute("BEGIN;")
            conn.execute("DELETE FROM users WHERE id = 'u1'")
            conn.execute("COMMIT;")

            for tbl in ("user_profiles", "conversations", "messages", "impact_matrix_metrics", "vector_memories"):
                cnt = conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0]
                self.assertEqual(cnt, 0, f"Tabulka {tbl} musí být po kaskádovém smazání uživatele prázdná.")
        finally:
            conn.close()

    def test_09_entrypoint_parity_and_reexport_hygiene(self):
        """Ověří jediný kanonický ASGI cíl backend.main:app z Dockerfile a čistý re-export v backend/app/main.py."""
        import ast

        dockerfile_text = (self.ROOT / "Dockerfile").read_text(encoding="utf-8")
        self.assertIn("gunicorn -k uvicorn.workers.UvicornWorker backend.main:app", dockerfile_text)
        self.assertIn("--workers 4", dockerfile_text)
        self.assertIn("--threads 4", dockerfile_text)
        self.assertIn("--no-control-socket", dockerfile_text)
        self.assertIn("HOME=/run/omnis", dockerfile_text)
        self.assertIn("/readyz", dockerfile_text)

        main_text = (self.ROOT / "backend" / "main.py").read_text(encoding="utf-8")
        self.assertIn('@app.get("/livez"', main_text)
        self.assertIn('@app.get("/readyz"', main_text)
        self.assertIn("allow_credentials=False", main_text)
        self.assertIn("await _initialize_runtime_state(application)", main_text)

        app_main_text = (self.ROOT / "backend" / "app" / "main.py").read_text(encoding="utf-8")
        self.assertNotIn("FastAPI(", app_main_text)
        tree = ast.parse(app_main_text)
        imported_modules = {
            node.module for node in ast.walk(tree) if isinstance(node, ast.ImportFrom) and node.module
        }
        self.assertIn("backend.main", imported_modules)
        self.assertIn("backend.system", imported_modules)


if __name__ == "__main__":
    unittest.main()
