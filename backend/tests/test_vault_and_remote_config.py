"""
O.M.N.I.S. Zero-Secret Client & Encrypted Server Vault Test Suite
Ověřuje:
1. Obálkové šifrování (`vault_crypto`): AES-GCM / autentizovaný CTR+HMAC roundtrip,
   detekci narušení integrity (tampering), maskování tajných hodnot a derivaci KEK.
2. DDL & Architektonická integrita (`init.sql`, `models.py`, `.env.example`, `docker-compose.yml`).
3. Dynamická konfigurace, Zero-Secret Bootstrap, RBAC (401/403 vs ADMIN_OPERATOR),
   live hot-rotace klíčů do `GeminiKeyPool`, pre-auth `client-gate` a preference uživatele.
"""

from __future__ import annotations

import asyncio
import importlib.util
import os
import unittest
from pathlib import Path

from backend.security.vault_crypto import (
    _HAS_AESGCM,
    build_vault_aad,
    decrypt_secret,
    encrypt_secret,
    mask_secret,
)

HAS_FASTAPI = importlib.util.find_spec("fastapi") is not None
HAS_SQLALCHEMY = importlib.util.find_spec("sqlalchemy") is not None


class TestVaultCryptoAndInvariants(unittest.TestCase):
    ROOT = Path(__file__).resolve().parents[2]

    @unittest.skipUnless(_HAS_AESGCM, "Vyžaduje balík cryptography (AES-256-GCM)")
    def test_01_encrypt_decrypt_roundtrip_and_tamper_detection(self):
        prev_mk = os.environ.get("VAULT_MASTER_KEY")
        os.environ["VAULT_MASTER_KEY"] = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
        try:
            sample_key = "AIzaSyTestSecretKey1234567890ABCDEF"
            aad = build_vault_aad(provider="gemini", entry_id="test-entry-1")
            token = encrypt_secret(sample_key, aad=aad)

            self.assertTrue(token.startswith("v2:gcm:"))
            self.assertNotIn(sample_key, token)

            decrypted = decrypt_secret(token, aad=aad)
            self.assertEqual(decrypted, sample_key)

            # Detekce narušení integrity (pozměněný ciphertext nebo tag)
            tampered = token[:-2] + ("AA" if token[-2:] != "AA" else "BB")
            with self.assertRaises(Exception):
                decrypt_secret(tampered, aad=aad)
        finally:
            if prev_mk is None:
                os.environ.pop("VAULT_MASTER_KEY", None)
            else:
                os.environ["VAULT_MASTER_KEY"] = prev_mk

    def test_02_mask_secret_never_exposes_plaintext(self):
        sample = "AIzaSySecretTokenValueXYZ987654"
        masked = mask_secret(sample)
        self.assertNotIn("SecretTokenValue", masked)
        self.assertTrue(masked.startswith("AIzaSy"))
        self.assertTrue(masked.endswith("7654"))
        self.assertEqual(mask_secret("short"), "***")

    def test_03_sql_schema_and_config_templates_present(self):
        init_sql = (self.ROOT / "backend" / "db" / "init.sql").read_text(encoding="utf-8")
        for tbl in ("public.secret_vault", "public.runtime_config", "public.model_registry", "public.prompt_policies"):
            self.assertIn(tbl, init_sql)

        env_example = (self.ROOT / ".env.example").read_text(encoding="utf-8")
        self.assertIn("VAULT_MASTER_KEY=", env_example)

        engine_router = (self.ROOT / "backend" / "engine_router.py").read_text(encoding="utf-8")
        self.assertIn("get_current_user", engine_router)


@unittest.skipUnless(HAS_FASTAPI and HAS_SQLALCHEMY, "Vyžaduje fastapi a sqlalchemy (CI / Docker runtime)")
class TestVaultConfigServiceAndEndpoints(unittest.TestCase):
    def test_04_bootstrap_hides_raw_secrets_and_hot_rotates_key_pool(self):
        from backend.database import _MockSession
        from backend.gemini_service import key_pool
        from backend.models import User
        from backend.security.in_memory_store import _COLLECTIONS
        from backend.vault_config_service import (
            build_bootstrap_payload,
            build_client_gate_payload,
            seed_defaults_and_reload_vault,
            update_runtime_config_section,
            update_user_preferences,
            upsert_vault_key,
        )

        # Vyčištění mock kolekcí před testem
        for col in ("secret_vault", "runtime_config", "model_registry", "prompt_policies", "user_profiles"):
            _COLLECTIONS.get(col, {}).clear()

        async def _run():
            db = _MockSession()
            await seed_defaults_and_reload_vault(db)

            admin = User(id="u-admin", username="admin_op", email="susetofu@gmail.com", role="ADMIN_OPERATOR", is_active=True, is_approved=True)
            std_user = User(id="u-std", username="alice", email="alice@example.com", role="STANDARD_USER", is_active=True, is_approved=True)

            # 1. Pre-auth client gate nesmí odhalit žádné tajné údaje ani modely
            gate = await build_client_gate_payload(db)
            self.assertEqual(gate["min_supported_version_code"], 450)
            self.assertTrue(gate["online_only"])
            self.assertNotIn("keys", gate)

            # 2. Uložení API klíče adminem + hot-reload do key_pool
            fake_key = "AIzaSyVaultHotRotationKey000011112222"
            saved = await upsert_vault_key(
                slot_name="GEMINI_VAULT_TEST",
                provider="gemini",
                raw_value=fake_key,
                priority=1,
                is_active=True,
                admin_user=admin,
                db=db,
            )
            self.assertEqual(saved["slot_name"], "GEMINI_VAULT_TEST")
            self.assertNotIn(fake_key, str(saved))
            self.assertTrue(any(e.raw_key == fake_key for e in key_pool.entries))

            # 3. Bootstrap pro STANDARD_USER nesmí obsahovat vault summary ani surový klíč ani PRO-only modely
            std_boot = await build_bootstrap_payload(std_user, db)
            self.assertNotIn("admin_vault_summary", std_boot)
            self.assertNotIn(fake_key, str(std_boot))
            std_model_ids = [m["model_id"] for m in std_boot["models"]]
            self.assertIn("gemini-3.5-flash-lite", std_model_ids)
            self.assertNotIn("gemini-3.8-flash", std_model_ids)
            self.assertNotIn("gemma4:e4b", std_model_ids)
            self.assertNotIn("gemini-2.5-flash", std_model_ids)

            # 4. Bootstrap pro ADMIN_OPERATOR obsahuje maskovaný přehled trezoru, ale NIKDY surový klíč
            admin_boot = await build_bootstrap_payload(admin, db)
            self.assertIn("admin_vault_summary", admin_boot)
            self.assertNotIn(fake_key, str(admin_boot))

            # 5. Preference uživatele se uloží na server
            updated_prefs = await update_user_preferences(std_user, {"eco_mode": True, "language": "EN"}, db)
            self.assertTrue(updated_prefs["eco_mode"])
            self.assertEqual(updated_prefs["language"], "EN")

            # 6. Admin zvedne minimální verzi APK za běhu
            await update_runtime_config_section("client_gate", {"min_supported_version_code": 460}, admin, db)
            gate2 = await build_client_gate_payload(db)
            self.assertEqual(gate2["min_supported_version_code"], 460)

        asyncio.run(_run())

    def test_05_http_routes_rbac_and_zero_secret_leak(self):
        from fastapi.testclient import TestClient
        from backend.main import app
        from backend.security import create_access_token
        from backend.security.in_memory_store import _COLLECTIONS, fs_set_doc

        _COLLECTIONS.setdefault("users", {}).clear()
        fs_set_doc("users", "u-std", {
            "id": "u-std", "username": "alice", "email": "alice@example.com",
            "role": "STANDARD_USER", "is_active": True, "is_approved": True,
        })
        fs_set_doc("users", "u-adm", {
            "id": "u-adm", "username": "boss", "email": "susetofu@gmail.com",
            "role": "ADMIN_OPERATOR", "is_active": True, "is_approved": True,
        })

        std_token = create_access_token({"sub": "alice", "role": "STANDARD_USER"})
        adm_token = create_access_token({"sub": "boss", "role": "ADMIN_OPERATOR"})

        client = TestClient(app)

        # Pre-auth gate je dostupný bez tokenu
        r_gate = client.get("/api/v1/client-gate")
        self.assertEqual(r_gate.status_code, 200)
        self.assertIn("min_supported_version_code", r_gate.json())

        # Bootstrap bez tokenu -> 401
        self.assertEqual(client.get("/api/v1/config/bootstrap").status_code, 401)

        # AI proxy bez tokenu -> 401
        self.assertEqual(client.post("/api/v1/inference/dialectic", json={"thesis": "test"}).status_code, 401)

        # Admin vault endpoints pro STANDARD_USER -> 403
        self.assertEqual(
            client.get("/api/v1/admin/vault/keys", headers={"Authorization": f"Bearer {std_token}"}).status_code,
            403,
        )

        # Admin vloží klíč -> 200 a odpověď neobsahuje plaintext
        secret_key = "AIzaSyHttpVaultIntegrationSecret999999"
        r_put = client.post(
            "/api/v1/admin/vault/keys",
            headers={"Authorization": f"Bearer {adm_token}"},
            json={"slot_name": "HTTP_TEST_SLOT", "provider": "gemini", "raw_value": secret_key, "priority": 5, "is_active": True},
        )
        self.assertEqual(r_put.status_code, 200)
        self.assertNotIn(secret_key, r_put.text)

        # Bootstrap pro přihlášeného uživatele -> 200 + X-Config-Version header
        r_boot = client.get("/api/v1/config/bootstrap", headers={"Authorization": f"Bearer {std_token}"})
        self.assertEqual(r_boot.status_code, 200)
        self.assertIn("X-Config-Version", r_boot.headers)
        self.assertNotIn(secret_key, r_boot.text)

    def test_06_admin_vault_sequence_and_rbac_key_slot_enforcement(self):
        from fastapi.testclient import TestClient
        from backend.main import app
        from backend.security import create_access_token
        from backend.security.in_memory_store import _COLLECTIONS, fs_set_doc

        _COLLECTIONS.setdefault("users", {}).clear()
        fs_set_doc("users", "u-std-seq", {
            "id": "u-std-seq", "username": "alice_seq", "email": "alice_seq@example.com",
            "role": "STANDARD_USER", "is_active": True, "is_approved": True,
        })
        fs_set_doc("users", "u-adm-seq", {
            "id": "u-adm-seq", "username": "boss_seq", "email": "boss_seq@omnis.local",
            "role": "ADMIN_OPERATOR", "is_active": True, "is_approved": True,
        })

        std_token = create_access_token({"sub": "alice_seq", "role": "STANDARD_USER"})
        adm_token = create_access_token({"sub": "boss_seq", "role": "ADMIN_OPERATOR"})
        client = TestClient(app)

        for idx, slot in enumerate(("GEMINI_PRIMARY", "GEMINI_BACKUP_2", "GEMINI_BACKUP_3"), start=1):
            r = client.post(
                "/api/v1/admin/vault/keys",
                headers={"Authorization": f"Bearer {adm_token}"},
                json={
                    "slot_name": slot,
                    "provider": "gemini",
                    "raw_value": f"AIzaSyVaultSeqTestKey0000{idx}11112222",
                    "priority": idx * 10,
                    "is_active": True,
                },
            )
            self.assertEqual(r.status_code, 200)

        # STANDARD_USER nesmí číst ani měnit sekvenci klíčů (403)
        self.assertEqual(
            client.get("/api/v1/admin/vault/sequence", headers={"Authorization": f"Bearer {std_token}"}).status_code,
            403,
        )
        self.assertEqual(
            client.put(
                "/api/v1/admin/vault/sequence",
                headers={"Authorization": f"Bearer {std_token}"},
                json={"action": "SET_SLOT", "slot_name": "GEMINI_BACKUP_2", "mode": "MANUAL"},
            ).status_code,
            403,
        )
        # STANDARD_USER nesmí podstrčit key_slot při inferenci (403)
        self.assertEqual(
            client.post(
                "/api/v1/inference/cascade",
                headers={"Authorization": f"Bearer {std_token}"},
                json={"prompt": "test", "key_slot": "GEMINI_BACKUP_2"},
            ).status_code,
            403,
        )

        # ADMIN_OPERATOR zamkne slot 2 + model, pak rotuje NEXT na slot 3 a vrátí AUTO
        r_pin = client.put(
            "/api/v1/admin/vault/sequence",
            headers={"Authorization": f"Bearer {adm_token}"},
            json={
                "action": "SET_SLOT",
                "slot_name": "GEMINI_BACKUP_2",
                "mode": "MANUAL",
                "execution_model": "gemini-3.8-flash",
            },
        )
        self.assertEqual(r_pin.status_code, 200)
        cfg_pin = r_pin.json()["admin_execution_config"]
        self.assertEqual(cfg_pin["key_rotation_mode"], "MANUAL")
        self.assertEqual(cfg_pin["pinned_key_slot"], "GEMINI_BACKUP_2")
        self.assertEqual(cfg_pin["execution_model"], "gemini-3.8-flash")

        r_next = client.put(
            "/api/v1/admin/vault/sequence",
            headers={"Authorization": f"Bearer {adm_token}"},
            json={"action": "NEXT"},
        )
        self.assertEqual(r_next.status_code, 200)
        self.assertEqual(r_next.json()["admin_execution_config"]["pinned_key_slot"], "GEMINI_BACKUP_3")

        r_auto = client.put(
            "/api/v1/admin/vault/sequence",
            headers={"Authorization": f"Bearer {adm_token}"},
            json={"action": "SET_MODE", "mode": "AUTO"},
        )
        self.assertEqual(r_auto.status_code, 200)
        self.assertEqual(r_auto.json()["admin_execution_config"]["key_rotation_mode"], "AUTO")


class TestThreeKeySequenceAndModelUnification(unittest.TestCase):
    def test_llm_cascade_three_key_failover_manual_pin_and_preferred_model(self):
        from backend.app.llm_cascade import LLMCascadeRouter

        router = LLMCascadeRouter()
        router.reload_from_vault({
            "gemini_entries": [
                ("GEMINI_PRIMARY", "AIzaSyTestKey1111111111"),
                ("GEMINI_BACKUP_2", "AIzaSyTestKey2222222222"),
                ("GEMINI_BACKUP_3", "AIzaSyTestKey3333333333"),
            ],
            "key_rotation_mode": "AUTO",
            "execution_model": "gemini-3.5-flash-lite",
            "reset_breakers": True,
        })

        calls = []

        async def _fake_gemini(api_key, _messages, timeout=12.0, model_override=None):  # noqa: ARG001
            calls.append((api_key, model_override))
            if api_key == "AIzaSyTestKey1111111111":
                raise RuntimeError("HTTP 429 Too Many Requests: quota exhausted")
            return f"ok:{model_override}:{api_key[-4:]}"

        router._call_gemini_rest = _fake_gemini  # type: ignore[method-assign]

        # 1. AUTO failover ze slotu 1 (429) -> slot 2 + preferovaný model gemini-3.5-flash-lite
        res_auto = asyncio.run(
            router.generate_completion(
                [{"role": "user", "content": "ahoj"}],
                preferred_model="gemini-3.5-flash-lite",
            )
        )
        self.assertEqual(res_auto["status"], "success")
        self.assertEqual(res_auto["key_slot_used"], "GEMINI_BACKUP_2")
        self.assertEqual(res_auto["model_used"], "gemini-3.5-flash-lite")
        self.assertEqual(calls[0], ("AIzaSyTestKey1111111111", "gemini-3.5-flash-lite"))
        self.assertEqual(calls[1], ("AIzaSyTestKey2222222222", "gemini-3.5-flash-lite"))

        # 2. MANUAL pinning na GEMINI_BACKUP_3
        calls.clear()
        res_manual = asyncio.run(
            router.generate_completion(
                [{"role": "user", "content": "ahoj"}],
                preferred_model="gemini-3.8-flash",
                preferred_key_slot="GEMINI_BACKUP_3",
            )
        )
        self.assertEqual(res_manual["status"], "success")
        self.assertEqual(res_manual["key_slot_used"], "GEMINI_BACKUP_3")
        self.assertEqual(res_manual["model_used"], "gemini-3.8-flash")
        self.assertEqual(calls, [("AIzaSyTestKey3333333333", "gemini-3.8-flash")])

    def test_rate_limit_guard_and_vault_canonical_models_are_unified(self):
        root = Path(__file__).resolve().parents[2]
        guard_src = (root / "backend" / "security" / "rate_limit_guard.py").read_text(encoding="utf-8")
        vault_src = (root / "backend" / "vault_config_service.py").read_text(encoding="utf-8")
        for canonical_model in (
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "llama-3.3-70b-versatile",
            "openrouter/free",
        ):
            self.assertIn(canonical_model, guard_src)
            self.assertIn(canonical_model, vault_src)
        for phantom in ("gemma-4-26b-a4b-it", "gemma-4-31b-it", "gemma4-local", "gemma4:e4b", "gemma4_local", "gemini-2.5-flash"):
            self.assertNotIn(phantom, guard_src)


if __name__ == "__main__":
    unittest.main()
