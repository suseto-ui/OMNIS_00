"""
O.M.N.I.S. Server Vault Envelope Cryptography (backend/security/vault_crypto.py)
Šifruje API klíče a citlivé konfigurace před uložením do PostgreSQL 17.
Primárně používá AES-256-GCM (`cryptography`), s bezpečným čistě-stdlib
autentizovaným fallbackem (CTR + HMAC-SHA256) v minimálních bězích.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import logging
import os
import secrets
from typing import Optional

from backend.security.env_secrets import get_secret

logger = logging.getLogger("omnis.security.vault_crypto")

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore
    _HAS_AESGCM = True
except Exception:  # pragma: no cover - minimální prostředí bez balíku cryptography
    AESGCM = None
    _HAS_AESGCM = False


def _resolve_master_key_bytes() -> bytes:
    """
    Odvozuje 32-bajtový šifrovací klíč KEK z `VAULT_MASTER_KEY` (prioritně)
    nebo ze `SECRET_KEY` pomocí doménově odděleného HMAC-SHA256.
    """
    explicit = (get_secret("VAULT_MASTER_KEY") or os.getenv("VAULT_MASTER_KEY") or "").strip()
    if explicit:
        return hashlib.sha256(b"OMNIS_VAULT_KEK_EXPLICIT_v1|" + explicit.encode("utf-8")).digest()

    try:
        from backend.security.auth_utils import SECRET_KEY
        secret_key = SECRET_KEY
    except ImportError:
        secret_key = (get_secret("SECRET_KEY") or os.getenv("SECRET_KEY") or "omnis-dev-fallback-secret-key").strip()

    if os.getenv("ENV", "").strip().lower() == "production":
        logger.warning(
            "VAULT_MASTER_KEY není explicitně nastaven — používám odvozený klíč ze SECRET_KEY. "
            "Pro produkci doporučujeme samostatný VAULT_MASTER_KEY."
        )
    return hmac.new(
        secret_key.encode("utf-8"),
        b"OMNIS_VAULT_KEK_DERIVED_v1",
        hashlib.sha256,
    ).digest()


def mask_secret(raw: Optional[str]) -> str:
    """Vytvoří bezpečný maskovaný náhled tajemství bez expozice celého klíče."""
    cleaned = (raw or "").strip()
    if not cleaned:
        return "[NENÍ NASTAVEN]"
    if len(cleaned) <= 10:
        return "***"
    return f"{cleaned[:6]}...{cleaned[-4:]}"


def _xor_keystream(key: bytes, nonce: bytes, data: bytes) -> bytes:
    out = bytearray(len(data))
    offset = 0
    counter = 0
    while offset < len(data):
        block = hashlib.sha256(key + nonce + counter.to_bytes(4, "big")).digest()
        chunk = data[offset : offset + len(block)]
        for i, b in enumerate(chunk):
            out[offset + i] = b ^ block[i]
        offset += len(chunk)
        counter += 1
    return bytes(out)


def encrypt_secret(plaintext: str, aad: str = "") -> str:
    """Zašifruje řetězec pomocí AEAD (AES-256-GCM nebo fallback CTR+HMAC)."""
    raw_bytes = (plaintext or "").encode("utf-8")
    aad_bytes = (aad or "").encode("utf-8")
    kek = _resolve_master_key_bytes()
    nonce = secrets.token_bytes(12)

    if _HAS_AESGCM and AESGCM is not None:
        ct = AESGCM(kek).encrypt(nonce, raw_bytes, aad_bytes or None)
        return "v1:gcm:" + base64.urlsafe_b64encode(nonce).decode("ascii") + ":" + base64.urlsafe_b64encode(ct).decode("ascii")

    enc_key = hmac.new(kek, b"enc", hashlib.sha256).digest()
    mac_key = hmac.new(kek, b"mac", hashlib.sha256).digest()
    ct = _xor_keystream(enc_key, nonce, raw_bytes)
    mac = hmac.new(mac_key, b"v1:ctr:" + nonce + aad_bytes + ct, hashlib.sha256).digest()
    return (
        "v1:ctr:"
        + base64.urlsafe_b64encode(nonce).decode("ascii")
        + ":"
        + base64.urlsafe_b64encode(ct).decode("ascii")
        + ":"
        + base64.urlsafe_b64encode(mac).decode("ascii")
    )


def decrypt_secret(token: str, aad: str = "") -> str:
    """Dešifruje hodnotu z `secret_vault` a ověří její integritu."""
    if not token:
        return ""
    parts = token.split(":")
    if len(parts) < 4 or parts[0] != "v1":
        raise ValueError("Nepodporovaný formát šifrovaného záznamu v trezoru.")

    kek = _resolve_master_key_bytes()
    aad_bytes = (aad or "").encode("utf-8")
    scheme = parts[1]

    if scheme == "gcm" and len(parts) == 4:
        if not _HAS_AESGCM or AESGCM is None:
            raise RuntimeError("K dešifrování GCM záznamu je vyžadován balík cryptography.")
        nonce = base64.urlsafe_b64decode(parts[2].encode("ascii"))
        ct = base64.urlsafe_b64decode(parts[3].encode("ascii"))
        return AESGCM(kek).decrypt(nonce, ct, aad_bytes or None).decode("utf-8")

    if scheme == "ctr" and len(parts) == 5:
        nonce = base64.urlsafe_b64decode(parts[2].encode("ascii"))
        ct = base64.urlsafe_b64decode(parts[3].encode("ascii"))
        mac = base64.urlsafe_b64decode(parts[4].encode("ascii"))
        enc_key = hmac.new(kek, b"enc", hashlib.sha256).digest()
        mac_key = hmac.new(kek, b"mac", hashlib.sha256).digest()
        expected_mac = hmac.new(mac_key, b"v1:ctr:" + nonce + aad_bytes + ct, hashlib.sha256).digest()
        if not hmac.compare_digest(mac, expected_mac):
            raise ValueError("Selhala kryptografická kontrola integrity záznamu v trezoru.")
        return _xor_keystream(enc_key, nonce, ct).decode("utf-8")

    raise ValueError("Poškozený nebo neplatný šifrovaný záznam v trezoru.")
