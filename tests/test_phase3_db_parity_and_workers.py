"""
O.M.N.I.S. APEX v4.6.0-GA — FÁZE 3 verifikační testy (kompatibilní s pytest i pure-stdlib unittest).

Ověřuje:
1. Alembic migraci 0006_rate_limit_and_breaker.py: řetězení na 0005, UNLOGGED pouze pro BURST okna,
   běžnou LOGGED tabulku pro daily_quota_usage, provider_breaker_state s CHECK constrainty,
   LISTEN/NOTIFY trigger omnis_breaker_updated a přítomnost downgrade().
2. Kódovou strukturu atomických UPSERTů (INSERT ... ON CONFLICT DO UPDATE RETURNING) a fail-closed
   zákaz in-memory fallbacku v ENV=production u InferenceRateLimiter.
3. Multi-worker nastavení Dockerfile (--workers 4) a ElectricSQL 1.8.1 WAL ochranu
   (max_slot_wal_keep_size + název publikace bez pomlček).
4. Room zálohovací výjimky (backup_rules.xml & data_extraction_rules.xml) vylučující
   omnis_encrypted_db, omnis_local_db i omnis_database včetně -wal/-shm.
5. Idempotentní SQLite simulaci tabulek migrace 0006 (burst buckets, daily quota, breaker state).
"""

from __future__ import annotations

import ast
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent


class TestPhase3DbParityAndWorkers(unittest.TestCase):
    def test_migration_0006_structure_and_unlogged_vs_logged_policy(self) -> None:
        mig_path = ROOT / "alembic/versions/0006_rate_limit_and_breaker.py"
        self.assertTrue(mig_path.exists(), "Migrace 0006_rate_limit_and_breaker.py musí existovat.")
        src = mig_path.read_text(encoding="utf-8")
        tree = ast.parse(src, filename=str(mig_path))

        self.assertIn('revision: str = "0006_rate_limit_and_breaker"', src)
        self.assertIn('down_revision: Union[str, Sequence[str], None] = "0005_orthogonal_8d_weights_and_deep_dive"', src)
        self.assertLessEqual(len("0006_rate_limit_and_breaker"), 64)

        func_names = {n.name for n in tree.body if isinstance(n, ast.FunctionDef)}
        self.assertIn("upgrade", func_names)
        self.assertIn("downgrade", func_names)

        # UNLOGGED pouze pro rate_limit_burst_buckets
        self.assertIn("CREATE UNLOGGED TABLE IF NOT EXISTS public.rate_limit_burst_buckets", src)
        # daily_quota_usage NESMÍ být UNLOGGED (denní kvóty a billing)
        self.assertNotIn("CREATE UNLOGGED TABLE IF NOT EXISTS public.daily_quota_usage", src)
        self.assertIn("CREATE TABLE IF NOT EXISTS public.daily_quota_usage", src)
        # provider_breaker_state + LISTEN/NOTIFY
        self.assertIn("CREATE TABLE IF NOT EXISTS public.provider_breaker_state", src)
        self.assertIn("omnis_breaker_updated", src)
        self.assertIn("pg_notify", src)
        self.assertIn("trg_provider_breaker_notify", src)
        for provider in ("groq", "gemini", "openrouter"):
            self.assertIn(f'"{provider}"', src)
        self.assertIn("DROP TRIGGER IF EXISTS trg_provider_breaker_notify", src)
        self.assertIn("GRANT SELECT, INSERT, UPDATE, DELETE ON", src)

    def test_rate_limiter_uses_atomic_pg_upserts_and_fail_closed_prod(self) -> None:
        rl_path = ROOT / "backend/security/rate_limit_guard.py"
        src = rl_path.read_text(encoding="utf-8")
        ast.parse(src, filename=str(rl_path))

        self.assertIn("INSERT INTO public.rate_limit_burst_buckets", src)
        self.assertIn("ON CONFLICT (bucket_key, window_start_epoch) DO UPDATE SET", src)
        self.assertIn("RETURNING hit_count", src)
        self.assertIn("INSERT INTO public.daily_quota_usage", src)
        self.assertIn("ON CONFLICT (user_id, usage_date_utc) DO UPDATE SET", src)
        self.assertIn("RETURNING requests_count, total_tokens_used, cost_usd", src)
        self.assertIn("In-memory rate limiter je v ENV=production zakázán", src)
        self.assertIn("asyncio.CancelledError", src)
        self.assertIn('"X-Omnis-Retry-Scope": "BURST"', src)
        self.assertIn('"X-Omnis-Retry-Scope": "DAILY_QUOTA"', src)

    def test_dockerfile_workers_4_and_electric_wal_protection(self) -> None:
        dockerfile = (ROOT / "Dockerfile").read_text(encoding="utf-8")
        self.assertIn("--workers 4", dockerfile)
        self.assertIn("--threads 4", dockerfile)
        self.assertIn("--no-control-socket", dockerfile)

        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        self.assertIn("electricsql/electric:1.8.1", compose)
        m_wal = re.search(r"max_slot_wal_keep_size=([0-9]+[GMK]B)", compose)
        self.assertIsNotNone(m_wal, "docker-compose.yml musí nastavovat max_slot_wal_keep_size.")

        pub_matches = re.findall(r"pubname='([^']+)'", compose)
        self.assertTrue(pub_matches, "docker-compose.yml musí ověřovat PG publikaci.")
        for pub in pub_matches:
            self.assertNotIn("-", pub, f"Název publikace/proudu nesmí obsahovat pomlčku: {pub}")

    def test_android_backup_rules_exclude_all_room_dbs_and_wal(self) -> None:
        for rel in (
            "app/src/main/res/xml/backup_rules.xml",
            "app/src/main/res/xml/data_extraction_rules.xml",
        ):
            xml_text = (ROOT / rel).read_text(encoding="utf-8")
            for db_base in ("omnis_encrypted_db", "omnis_local_db", "omnis_database"):
                for suffix in ("", "-wal", "-shm"):
                    self.assertIn(f'path="{db_base}{suffix}"', xml_text, f"{rel} musí vylučovat {db_base}{suffix}")

    def test_sqlite_schema_simulation_for_0006_tables(self) -> None:
        conn = sqlite3.connect(":memory:")
        try:
            conn.executescript(
                """
                CREATE TABLE rate_limit_burst_buckets (
                    bucket_key TEXT NOT NULL,
                    window_start_epoch INTEGER NOT NULL,
                    hit_count INTEGER NOT NULL DEFAULT 0,
                    expires_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (bucket_key, window_start_epoch)
                );
                CREATE TABLE daily_quota_usage (
                    user_id TEXT NOT NULL,
                    usage_date_utc TEXT NOT NULL,
                    requests_count INTEGER NOT NULL DEFAULT 0,
                    prompt_tokens_used INTEGER NOT NULL DEFAULT 0,
                    completion_tokens_used INTEGER NOT NULL DEFAULT 0,
                    total_tokens_used INTEGER NOT NULL DEFAULT 0,
                    cost_usd REAL NOT NULL DEFAULT 0.0,
                    blocked_429_count INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (user_id, usage_date_utc)
                );
                CREATE TABLE provider_breaker_state (
                    provider TEXT PRIMARY KEY,
                    state TEXT NOT NULL DEFAULT 'CLOSED' CHECK (state IN ('CLOSED', 'OPEN', 'HALF_OPEN')),
                    failure_count INTEGER NOT NULL DEFAULT 0,
                    retry_scope TEXT CHECK (retry_scope IS NULL OR retry_scope IN ('BURST', 'DAILY_QUOTA'))
                );
                """
            )
            # Ověření atomického ON CONFLICT DO UPDATE RETURNING (SQLite 3.35+)
            hit1 = conn.execute(
                """
                INSERT INTO rate_limit_burst_buckets (bucket_key, window_start_epoch, hit_count, expires_at, updated_at)
                VALUES ('user:inference:u1', 1700000040, 1, '2026-12-23T00:02:00Z', '2026-12-23T00:00:00Z')
                ON CONFLICT (bucket_key, window_start_epoch) DO UPDATE SET hit_count = hit_count + 1
                RETURNING hit_count
                """
            ).fetchone()[0]
            hit2 = conn.execute(
                """
                INSERT INTO rate_limit_burst_buckets (bucket_key, window_start_epoch, hit_count, expires_at, updated_at)
                VALUES ('user:inference:u1', 1700000040, 1, '2026-12-23T00:02:00Z', '2026-12-23T00:00:05Z')
                ON CONFLICT (bucket_key, window_start_epoch) DO UPDATE SET hit_count = hit_count + 1
                RETURNING hit_count
                """
            ).fetchone()[0]
            self.assertEqual((hit1, hit2), (1, 2))

            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute("INSERT INTO provider_breaker_state (provider, state) VALUES ('gemini', 'INVALID')")
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute(
                    "INSERT INTO provider_breaker_state (provider, state, retry_scope) VALUES ('groq', 'OPEN', 'WRONG')"
                )
        finally:
            conn.close()


if __name__ == "__main__":
    unittest.main()
