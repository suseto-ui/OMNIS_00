"""
Ověřovací sada testů pro P0 (PostgreSQL advisory lock pod Gunicorn --workers 4)
a P1 (fail-closed Vault v2 AES-256-GCM + AAD + Expand-and-Contract re-šifrování).

Kompatibilní s `pytest` i `python3 -m unittest`.
Testy závislé na `sqlalchemy` / `cryptography` jsou korektně podmíněny dostupností
balíků, aby lokální běh bez CI závislostí nehlásil falešný úspěch.
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import hmac
import importlib.util
import os
import unittest
from contextlib import contextmanager
from typing import Any, Dict, Iterator, List, Optional

from backend.security.vault_crypto import (
    _HAS_AESGCM,
    VaultCryptoError,
    VaultKeyConfigurationError,
    _resolve_master_key_bytes,
    _xor_keystream,
    build_vault_aad,
    decrypt_secret,
    encrypt_secret,
    reencrypt_legacy_token_to_v2,
    validate_vault_master_key_for_startup,
)

HAS_SQLALCHEMY = importlib.util.find_spec("sqlalchemy") is not None


@contextmanager
def _patched_env(updates: Dict[str, Optional[str]]) -> Iterator[None]:
    """Bezpečně nastaví/smaže proměnné prostředí i případnou cache v env_secrets."""
    try:
        from backend.security import env_secrets

        cache = getattr(env_secrets, "_SECRET_CACHE", None)
    except Exception:
        cache = None

    saved_env: Dict[str, Optional[str]] = {k: os.environ.get(k) for k in updates}
    saved_cache: Dict[str, Any] = {}
    if isinstance(cache, dict):
        for k in updates:
            if k in cache:
                saved_cache[k] = cache[k]
                cache.pop(k, None)

    try:
        for k, v in updates.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
        yield
    finally:
        for k, v in saved_env.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
        if isinstance(cache, dict):
            for k in updates:
                cache.pop(k, None)
            cache.update(saved_cache)


def _make_legacy_v1_ctr_token(plaintext: str, kek: bytes, nonce: bytes) -> str:
    """Vyrobí historický `v1:ctr:` token kompatibilní s původní implementací pro migrační test."""
    enc_key = hmac.new(kek, b"enc", hashlib.sha256).digest()
    mac_key = hmac.new(kek, b"mac", hashlib.sha256).digest()
    ct = _xor_keystream(enc_key, nonce, plaintext.encode("utf-8"))
    mac = hmac.new(mac_key, b"v1:ctr:" + nonce + ct, hashlib.sha256).digest()
    return (
        "v1:ctr:"
        + base64.urlsafe_b64encode(nonce).decode("ascii")
        + ":"
        + base64.urlsafe_b64encode(ct).decode("ascii")
        + ":"
        + base64.urlsafe_b64encode(mac).decode("ascii")
    )


class _FakeLockState:
    def __init__(self) -> None:
        self._lock = asyncio.Lock()
        self.acquire_count = 0
        self.release_count = 0
        self.active_workers = 0
        self.max_concurrent_workers = 0
        self.events: List[str] = []


class _FakeLockConnection:
    def __init__(self, state: _FakeLockState, worker_name: str) -> None:
        self.state = state
        self.worker_name = worker_name
        self._held = False

    async def execute(self, statement: Any, params: Optional[Dict[str, Any]] = None) -> None:
        sql = str(statement)
        if "pg_advisory_lock(" in sql:
            await self.state._lock.acquire()
            self._held = True
            self.state.acquire_count += 1
            self.state.events.append(f"lock:{self.worker_name}")
        elif "pg_advisory_unlock(" in sql:
            if self._held:
                self._held = False
                self.state.release_count += 1
                self.state.events.append(f"unlock:{self.worker_name}")
                self.state._lock.release()
        else:
            raise AssertionError(f"Unexpected SQL statement in lock fake: {sql}")


@unittest.skipUnless(HAS_SQLALCHEMY, "Vyžaduje sqlalchemy (CI / Docker runtime)")
class TestP0AdvisoryLocking(unittest.TestCase):
    def test_a_concurrent_migrations_are_serialized_and_unlocked_on_exception(self) -> None:
        from backend.database import ALEMBIC_MIGRATION_LOCK_ID, run_with_advisory_lock

        expected_lock_id = int.from_bytes(
            hashlib.blake2b(b"omnis_apex_alembic_migration_lock_v1", digest_size=8).digest(),
            byteorder="big",
            signed=True,
        )
        self.assertEqual(ALEMBIC_MIGRATION_LOCK_ID, expected_lock_id)
        self.assertGreaterEqual(ALEMBIC_MIGRATION_LOCK_ID, -(2**63))
        self.assertLess(ALEMBIC_MIGRATION_LOCK_ID, 2**63)

        async def _scenario() -> None:
            state = _FakeLockState()

            async def _worker(name: str, fail: bool) -> str:
                conn = _FakeLockConnection(state, name)

                async def _work() -> str:
                    state.active_workers += 1
                    state.max_concurrent_workers = max(
                        state.max_concurrent_workers, state.active_workers
                    )
                    state.events.append(f"start:{name}")
                    try:
                        await asyncio.sleep(0.02)
                        if fail:
                            raise RuntimeError(f"simulated migration failure in {name}")
                        return f"ok:{name}"
                    finally:
                        state.events.append(f"end:{name}")
                        state.active_workers -= 1

                return await run_with_advisory_lock(
                    conn, ALEMBIC_MIGRATION_LOCK_ID, _work, timeout_sec=5.0
                )

            results = await asyncio.gather(
                _worker("w1", fail=True),
                _worker("w2", fail=False),
                _worker("w3", fail=False),
                return_exceptions=True,
            )

            self.assertIsInstance(results[0], RuntimeError)
            self.assertEqual(results[1], "ok:w2")
            self.assertEqual(results[2], "ok:w3")
            self.assertEqual(state.max_concurrent_workers, 1)
            self.assertEqual(state.acquire_count, 3)
            self.assertEqual(state.release_count, 3)
            self.assertFalse(state._lock.locked())

        asyncio.run(_scenario())


class TestP1VaultCryptoFailClosedAndAad(unittest.TestCase):
    VALID_HEX_KEY = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
    VALID_HEX_KEY_V2 = "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100"
    LEGACY_SECRET_KEY = "unit-test-legacy-secret-key-not-for-prod-use-987654"

    def test_b_missing_or_short_vault_master_key_fails_closed_in_production(self) -> None:
        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": None,
                "VAULT_KEYRING_JSON": None,
                "VAULT_MASTER_KEY_K1": None,
                "SECRET_KEY": self.LEGACY_SECRET_KEY,
            }
        ):
            with self.assertRaises(VaultKeyConfigurationError):
                _resolve_master_key_bytes()
            if _HAS_AESGCM:
                with self.assertRaises(VaultKeyConfigurationError):
                    validate_vault_master_key_for_startup()

        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": "too-short-key",
                "VAULT_KEYRING_JSON": None,
                "VAULT_MASTER_KEY_K1": None,
            }
        ):
            with self.assertRaises(VaultKeyConfigurationError):
                _resolve_master_key_bytes()

        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": base64.b64encode(b"x" * 16).decode("ascii"),
                "VAULT_KEYRING_JSON": None,
                "VAULT_MASTER_KEY_K1": None,
            }
        ):
            with self.assertRaises(VaultKeyConfigurationError):
                _resolve_master_key_bytes()

    def test_b_aad_builder_uses_only_immutable_provider_and_id(self) -> None:
        aad_a = build_vault_aad(provider="GEMINI", entry_id="row-001")
        aad_b = build_vault_aad(provider="gemini", entry_id="row-001")
        self.assertEqual(aad_a, aad_b)
        self.assertIn("provider=gemini", aad_a)
        self.assertIn("id=row-001", aad_a)
        self.assertNotIn("slot_name", aad_a)

        with self.assertRaises(VaultCryptoError):
            build_vault_aad(provider="", entry_id="row-001")
        with self.assertRaises(VaultCryptoError):
            build_vault_aad(provider="gemini", entry_id="   ")

    def test_e_legacy_v1_ctr_blocked_by_default_and_readable_only_when_opted_in(self) -> None:
        sample_plain = "synthetic-legacy-token-value-123456"
        nonce = b"123456789012"
        derived_kek = hmac.new(
            self.LEGACY_SECRET_KEY.encode("utf-8"),
            b"OMNIS_VAULT_KEK_DERIVED_v1",
            hashlib.sha256,
        ).digest()
        legacy_token = _make_legacy_v1_ctr_token(sample_plain, derived_kek, nonce)
        aad = build_vault_aad(provider="gemini", entry_id="row-legacy-ctr")

        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": self.VALID_HEX_KEY,
                "SECRET_KEY": self.LEGACY_SECRET_KEY,
                "VAULT_ALLOW_LEGACY_DECRYPT": "false",
            }
        ):
            with self.assertRaises(VaultCryptoError):
                decrypt_secret(legacy_token, aad=aad)

            recovered = decrypt_secret(
                legacy_token,
                aad=aad,
                allow_legacy=True,
                allow_legacy_derived_kek=True,
            )
            self.assertEqual(recovered, sample_plain)

    @unittest.skipUnless(_HAS_AESGCM, "Vyžaduje balík cryptography (AES-256-GCM)")
    def test_c_aad_cross_row_binding_rejects_mismatched_row(self) -> None:
        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": self.VALID_HEX_KEY,
                "VAULT_ACTIVE_KEY_VERSION": "k1",
            }
        ):
            aad_a = build_vault_aad(provider="gemini", entry_id="entry-row-A")
            aad_b = build_vault_aad(provider="gemini", entry_id="entry-row-B")
            token = encrypt_secret("synthetic-secret-row-A", aad=aad_a)

            self.assertTrue(token.startswith("v2:gcm:k1:"))
            self.assertEqual(decrypt_secret(token, aad=aad_a), "synthetic-secret-row-A")

            with self.assertRaises(VaultCryptoError):
                decrypt_secret(token, aad=aad_b)

            with self.assertRaises(VaultCryptoError):
                decrypt_secret(token, aad="")

    @unittest.skipUnless(_HAS_AESGCM, "Vyžaduje balík cryptography (AES-256-GCM)")
    def test_d_tampered_gcm_tag_never_falls_back_to_ctr(self) -> None:
        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": self.VALID_HEX_KEY,
                "VAULT_ACTIVE_KEY_VERSION": "k1",
                "VAULT_ALLOW_LEGACY_DECRYPT": "true",
            }
        ):
            aad = build_vault_aad(provider="groq", entry_id="entry-row-tamper")
            token = encrypt_secret("synthetic-secret-tamper", aad=aad)
            parts = token.split(":")
            self.assertEqual(len(parts), 5)

            ct_bytes = bytearray(base64.urlsafe_b64decode(parts[4].encode("ascii")))
            ct_bytes[-1] ^= 0xFF
            parts[4] = base64.urlsafe_b64encode(bytes(ct_bytes)).decode("ascii")
            tampered_token = ":".join(parts)

            with self.assertRaises(VaultCryptoError) as ctx:
                decrypt_secret(tampered_token, aad=aad, allow_legacy=True, allow_legacy_derived_kek=True)
            self.assertIn("InvalidTag", str(ctx.exception))

    @unittest.skipUnless(_HAS_AESGCM, "Vyžaduje balík cryptography (AES-256-GCM)")
    def test_e_reencrypt_legacy_v1_ctr_and_v1_gcm_to_v2_gcm_aad(self) -> None:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM

        sample_plain = "synthetic-reencrypt-value-abcdef"
        nonce = b"abcdef123456"
        derived_kek = hmac.new(
            self.LEGACY_SECRET_KEY.encode("utf-8"),
            b"OMNIS_VAULT_KEK_DERIVED_v1",
            hashlib.sha256,
        ).digest()
        legacy_ctr = _make_legacy_v1_ctr_token(sample_plain, derived_kek, nonce)
        legacy_gcm_ct = AESGCM(derived_kek).encrypt(nonce, sample_plain.encode("utf-8"), None)
        legacy_gcm = (
            "v1:gcm:"
            + base64.urlsafe_b64encode(nonce).decode("ascii")
            + ":"
            + base64.urlsafe_b64encode(legacy_gcm_ct).decode("ascii")
        )

        with _patched_env(
            {
                "ENV": "production",
                "VAULT_MASTER_KEY": self.VALID_HEX_KEY_V2,
                "VAULT_ACTIVE_KEY_VERSION": "k2",
                "SECRET_KEY": self.LEGACY_SECRET_KEY,
                "VAULT_ALLOW_LEGACY_DECRYPT": "false",
            }
        ):
            for legacy_tok in (legacy_ctr, legacy_gcm):
                upgraded = reencrypt_legacy_token_to_v2(
                    legacy_tok,
                    provider="openrouter",
                    entry_id="entry-legacy-01",
                    allow_legacy_derived_kek=True,
                )
                self.assertTrue(upgraded.startswith("v2:gcm:k2:"))
                aad = build_vault_aad(provider="openrouter", entry_id="entry-legacy-01")
                self.assertEqual(decrypt_secret(upgraded, aad=aad, allow_legacy=False), sample_plain)

                # Idempotence: druhý běh vrátí identický v2 token
                again = reencrypt_legacy_token_to_v2(
                    upgraded,
                    provider="openrouter",
                    entry_id="entry-legacy-01",
                    allow_legacy_derived_kek=False,
                )
                self.assertEqual(again, upgraded)


if __name__ == "__main__":
    unittest.main()
