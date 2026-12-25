"""Pure-stdlib/mock unit tests for scripts/reencrypt_secret_vault_v2.py."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import hmac
import os
import pathlib
import sys
import types
import unittest
from unittest.mock import patch

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from scripts import reencrypt_secret_vault_v2 as script  # noqa: E402


class _FakeEntry:
    def __init__(self, entry_id: str, provider: str, encrypted_value: str) -> None:
        self.id = entry_id
        self.provider = provider
        self.encrypted_value = encrypted_value
        self.rotated_by = None


class _FakeScalars:
    def __init__(self, rows):
        self._rows = rows

    def all(self):
        return self._rows


class _FakeResult:
    def __init__(self, rows):
        self._rows = rows

    def scalars(self):
        return _FakeScalars(self._rows)


class _FakeSelectStmt:
    def __init__(self) -> None:
        self.for_update = False

    def with_for_update(self):
        self.for_update = True
        return self


class _FakeSession:
    def __init__(self, rows) -> None:
        self.rows = rows
        self.committed = False
        self.rolled_back = False
        self.saw_for_update = False
        self.executed_stmts = []

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, tb):
        return False

    async def execute(self, stmt):
        self.executed_stmts.append(stmt)
        if isinstance(stmt, _FakeSelectStmt):
            self.saw_for_update = stmt.for_update
            return _FakeResult(self.rows)
        return _FakeResult([])

    async def rollback(self):
        self.rolled_back = True

    async def commit(self):
        self.committed = True


def _build_fake_modules(session: _FakeSession):
    fake_sa = types.ModuleType("sqlalchemy")
    fake_sa.select = lambda _model: _FakeSelectStmt()
    fake_sa.text = lambda s: s

    fake_sa_ext = types.ModuleType("sqlalchemy.ext")
    fake_sa_async = types.ModuleType("sqlalchemy.ext.asyncio")
    fake_sa_async.AsyncSession = object
    fake_sa_async.async_sessionmaker = lambda *_a, **_kw: (lambda: session)

    fake_db = types.ModuleType("backend.database")
    fake_db.DATABASE_URL = ""
    fake_db.async_session_factory = lambda: session
    fake_db.create_maintenance_async_engine = lambda *_a, **_kw: None

    async def _noop_init():
        return None

    fake_db.init_db = _noop_init

    fake_models = types.ModuleType("backend.models")
    fake_models.SecretVaultEntry = object

    return {
        "sqlalchemy": fake_sa,
        "sqlalchemy.ext": fake_sa_ext,
        "sqlalchemy.ext.asyncio": fake_sa_async,
        "backend.database": fake_db,
        "backend.models": fake_models,
    }


class TestReencryptSecretVaultV2(unittest.TestCase):
    def _env_keys(self):
        secret_key = "unit-test-legacy-secret-key-only"
        new_kek_bytes = bytes(range(32))
        new_kek_b64 = base64.b64encode(new_kek_bytes).decode("ascii")
        legacy_derived_bytes = hmac.new(
            secret_key.encode("utf-8"), b"OMNIS_VAULT_KEK_DERIVED_v1", hashlib.sha256
        ).digest()
        return secret_key, new_kek_bytes, new_kek_b64, legacy_derived_bytes

    def test_dry_run_and_v2_idempotency(self) -> None:
        secret_key, _, new_kek_b64, _ = self._env_keys()
        rows = [
            _FakeEntry("slot-1", "gemini", "v2:gcm:k1:nonce:ct"),
            _FakeEntry("slot-2", "groq", "v1:gcm:nonce:ct"),
        ]
        session = _FakeSession(rows)
        fake_mods = _build_fake_modules(session)

        with (
            patch.dict(os.environ, {"VAULT_MASTER_KEY": new_kek_b64, "SECRET_KEY": secret_key}, clear=False),
            patch.dict(sys.modules, fake_mods),
            patch.object(script, "validate_vault_master_key_for_startup", return_value="k1"),
            patch.object(script, "get_token_key_version", side_effect=lambda t: "k1" if t.startswith("v2:gcm:k1:") else None),
            patch.object(script, "decrypt_secret", return_value="plain-never-printed"),
        ):
            stats = asyncio.run(
                script._migrate_vault_rows(
                    apply_changes=False,
                    allow_legacy_derived_kek=False,
                    target_key_version="k1",
                )
            )

        self.assertEqual(stats["mode"], "dry_run")
        self.assertEqual(stats["total"], 2)
        self.assertEqual(stats["already_v2_current"], 1)
        self.assertEqual(stats["legacy_v1_gcm"], 1)
        self.assertEqual(stats["migrated"], 0)
        self.assertEqual(stats["failed"], 0)
        self.assertFalse(session.committed)
        self.assertFalse(session.saw_for_update)
        self.assertFalse(any("lock_timeout" in str(s) for s in session.executed_stmts))

    def test_rejects_equal_decoded_kek_bytes_with_different_encodings(self) -> None:
        secret_key, _, _, legacy_derived_bytes = self._env_keys()
        # Same 32 bytes encoded as base64 (not matching SECRET_KEY raw string!)
        same_bytes_b64 = base64.b64encode(legacy_derived_bytes).decode("ascii")
        session = _FakeSession([])
        fake_mods = _build_fake_modules(session)

        with (
            patch.dict(os.environ, {"VAULT_MASTER_KEY": same_bytes_b64, "SECRET_KEY": secret_key}, clear=False),
            patch.dict(sys.modules, fake_mods),
            patch.object(script, "validate_vault_master_key_for_startup", return_value="k1"),
        ):
            with self.assertRaises(RuntimeError) as ctx:
                asyncio.run(
                    script._migrate_vault_rows(
                        apply_changes=False,
                        allow_legacy_derived_kek=True,
                        target_key_version="k1",
                    )
                )
        self.assertIn("32B bajty", str(ctx.exception))

    def test_rollback_on_corrupted_v1_row_in_apply_mode(self) -> None:
        secret_key, _, new_kek_b64, _ = self._env_keys()
        rows = [
            _FakeEntry("slot-ok", "gemini", "v1:gcm:ok:ct"),
            _FakeEntry("slot-bad", "groq", "v1:gcm:corrupted:ct"),
        ]
        session = _FakeSession(rows)
        fake_mods = _build_fake_modules(session)

        def _fake_reencrypt(token, **_kwargs):
            if "corrupted" in token:
                raise ValueError("InvalidTag")
            return "v2:gcm:k1:new:ct"

        with (
            patch.dict(os.environ, {"VAULT_MASTER_KEY": new_kek_b64, "SECRET_KEY": secret_key}, clear=False),
            patch.dict(sys.modules, fake_mods),
            patch.object(script, "validate_vault_master_key_for_startup", return_value="k1"),
            patch.object(script, "get_token_key_version", return_value=None),
            patch.object(script, "reencrypt_legacy_token_to_v2", side_effect=_fake_reencrypt),
        ):
            with self.assertRaises(RuntimeError) as ctx:
                asyncio.run(
                    script._migrate_vault_rows(
                        apply_changes=True,
                        allow_legacy_derived_kek=False,
                        target_key_version="k1",
                    )
                )

        self.assertIn("rollback", str(ctx.exception))
        self.assertTrue(session.saw_for_update)
        self.assertTrue(session.rolled_back)
        self.assertFalse(session.committed)


if __name__ == "__main__":
    unittest.main()
