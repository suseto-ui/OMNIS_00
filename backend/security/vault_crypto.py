"""
O.M.N.I.S. Server Vault Envelope Cryptography v2 (backend/security/vault_crypto.py)

Bezpečnostní invarianty (Expand-and-Contract):
  - V ENV=production musí být VAULT_MASTER_KEY explicitně nastaven a dekódovat se
    na přesně 32 bajtů (hex 64 znaků nebo base64/urlsafe-base64 -> 32 bajtů).
    Žádný fallback na SECRET_KEY ani hardcoded klíč není v produkci povolen.
  - Všechny NOVÉ zápisy používají výhradně AES-256-GCM (balík `cryptography`),
    unikátní 12bajtový CSPRNG nonce (`os.urandom(12)`), explicitní `key_version`
    (`v2:gcm:<key_version>:<nonce_b64>:<ct_tag_b64>`) a povinné neprázdné `aad`
    vázané výhradně na neměnné identifikátory řádku (`provider` + `id`).
  - Selhání integrity GCM (`InvalidTag`) nikdy tiše nespadne do CTR ani legacy režimu.
  - Legacy čtení (`v1:gcm:` bez AAD, `v1:ctr:`) je ve výchozím nastavení VYPNUTO
    (`allow_legacy=False` / `VAULT_ALLOW_LEGACY_DECRYPT=false`) a slouží pouze
    pro jednorázovou řízenou migraci přes `scripts/reencrypt_secret_vault_v2.py`.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import json
import logging
import os
import re
from typing import Dict, Optional

from backend.security.env_secrets import get_secret


def _is_production_env() -> bool:
    return os.getenv("ENV", "development").strip().lower() == "production"

logger = logging.getLogger("omnis.security.vault_crypto")

try:
    from cryptography.exceptions import InvalidTag  # type: ignore
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore

    _HAS_AESGCM = True
except ImportError:  # pragma: no cover - minimální prostředí bez balíku cryptography
    InvalidTag = ValueError  # type: ignore[misc,assignment]
    AESGCM = None
    _HAS_AESGCM = False

REQUIRED_KEY_BYTES = 32
GCM_NONCE_BYTES = 12
DEFAULT_KEY_VERSION = "k1"
_KEY_VERSION_RE = re.compile(r"^[A-Za-z0-9._-]{1,32}$")


class VaultCryptoError(ValueError):
    """Chyba šifrování, dešifrování, AAD nebo konfigurace KEK v serverovém trezoru."""


class VaultKeyConfigurationError(RuntimeError):
    """Fail-closed chyba neplatného nebo chybějícího VAULT_MASTER_KEY v produkci."""


def build_vault_aad(*, provider: str, entry_id: str) -> str:
    """
    Sestaví kanonické AAD výhradně z NEMĚNNÝCH sloupců řádku `secret_vault` (`provider`, `id`).
    Měnitelný alias `slot_name` do AAD nepatří (migrace 0003 přejmenovává sloty).
    """
    clean_provider = (provider or "").strip().lower()
    clean_id = (entry_id or "").strip()
    if not clean_provider or not clean_id:
        raise VaultCryptoError("AAD pro secret_vault vyžaduje neprázdné 'provider' a neměnné 'id'.")
    return f"omnis-vault-v2|provider={clean_provider}|id={clean_id}"


def _require_non_empty_aad(aad: Optional[str]) -> bytes:
    clean_aad = (aad or "").strip()
    if not clean_aad:
        raise VaultCryptoError("Povinné AAD nesmí být prázdné.")
    return clean_aad.encode("utf-8")


def _active_key_version() -> str:
    raw = (os.getenv("VAULT_ACTIVE_KEY_VERSION") or DEFAULT_KEY_VERSION).strip()
    if not _KEY_VERSION_RE.match(raw):
        raise VaultKeyConfigurationError("VAULT_ACTIVE_KEY_VERSION musí odpovídat vzoru [A-Za-z0-9._-]{1,32}.")
    return raw


def _decode_strict_32_byte_key(raw_value: str, *, label: str) -> bytes:
    cleaned = (raw_value or "").strip()
    if not cleaned:
        raise VaultKeyConfigurationError(f"{label} je prázdný.")

    # 1. Hexadecimální zápis (64 hex znaků -> 32 bajtů)
    if len(cleaned) == 64 and all(ch in "0123456789abcdefABCDEF" for ch in cleaned):
        return bytes.fromhex(cleaned)

    # 2. Standardní / URL-safe base64 (musí se dekódovat přesně na 32 bajtů)
    padded = cleaned + ("=" * ((4 - (len(cleaned) % 4)) % 4))
    for decoder in (base64.b64decode, base64.urlsafe_b64decode):
        try:
            decoded = decoder(padded.encode("ascii"))
        except (binascii.Error, ValueError, UnicodeEncodeError):
            continue
        if len(decoded) == REQUIRED_KEY_BYTES:
            return decoded

    raise VaultKeyConfigurationError(
        f"{label} musí být validní 32bajtový AES-256 klíč (64 hex znaků nebo base64 -> 32 bajtů)."
    )


def _load_keyring() -> Dict[str, bytes]:
    keyring: Dict[str, bytes] = {}
    raw_ring = (get_secret("VAULT_KEYRING_JSON") or os.getenv("VAULT_KEYRING_JSON") or "").strip()
    if raw_ring:
        try:
            parsed = json.loads(raw_ring)
        except json.JSONDecodeError as exc:
            raise VaultKeyConfigurationError(f"VAULT_KEYRING_JSON není validní JSON: {exc}") from exc
        if not isinstance(parsed, dict):
            raise VaultKeyConfigurationError("VAULT_KEYRING_JSON musí být JSON objekt {key_version: encoded_key}.")
        for ver, encoded in parsed.items():
            ver_clean = str(ver).strip()
            if not _KEY_VERSION_RE.match(ver_clean):
                raise VaultKeyConfigurationError(f"Neplatný identifikátor verze klíče v VAULT_KEYRING_JSON: {ver_clean}")
            keyring[ver_clean] = _decode_strict_32_byte_key(str(encoded), label=f"VAULT_KEYRING_JSON[{ver_clean}]")
    return keyring


def _resolve_master_key_bytes(key_version: Optional[str] = None) -> tuple[str, bytes]:
    """
    Vrátí `(key_version, key_bytes[32])` striktně fail-closed v ENV=production.
    Žádná tichá derivace ze SECRET_KEY ani hardcoded fallback klíč v produkci neexistuje.
    """
    active_ver = _active_key_version()
    requested_ver = (key_version or active_ver).strip()
    if not _KEY_VERSION_RE.match(requested_ver):
        raise VaultCryptoError(f"Neplatná verze klíče trezoru: {requested_ver!r}")

    keyring = _load_keyring()
    if requested_ver in keyring:
        return requested_ver, keyring[requested_ver]

    version_env_name = f"VAULT_MASTER_KEY_{requested_ver.upper().replace('.', '_').replace('-', '_')}"
    version_specific = (get_secret(version_env_name) or os.getenv(version_env_name) or "").strip()
    if version_specific:
        return requested_ver, _decode_strict_32_byte_key(version_specific, label=version_env_name)

    explicit = (get_secret("VAULT_MASTER_KEY") or os.getenv("VAULT_MASTER_KEY") or "").strip()
    if explicit:
        if key_version is None or requested_ver == active_ver:
            return active_ver, _decode_strict_32_byte_key(explicit, label="VAULT_MASTER_KEY")
        raise VaultKeyConfigurationError(
            f"Pro dešifrování záznamu s verzí klíče '{requested_ver}' není nakonfigurován odpovídající KEK."
        )

    raise VaultKeyConfigurationError(
        "CRITICAL: VAULT_MASTER_KEY není nastaven. Generujte 32bajtový AES-256 klíč (hex/base64) "
        "bez fallbacku na SECRET_KEY."
    )


def _resolve_legacy_derived_kek() -> bytes:
    """Pouze pro explicitní jednorázovou migraci historických řádků přes scripts/reencrypt_secret_vault_v2.py."""
    raw_secret = (get_secret("SECRET_KEY") or os.getenv("SECRET_KEY") or "").strip()
    if not raw_secret:
        raise VaultKeyConfigurationError("Pro odvození legacy KEK je vyžadován explicitní SECRET_KEY.")
    return hmac.new(raw_secret.encode("utf-8"), b"OMNIS_VAULT_KEK_DERIVED_v1", hashlib.sha256).digest()


def _resolve_legacy_explicit_kek() -> bytes:
    explicit = (get_secret("VAULT_MASTER_KEY") or os.getenv("VAULT_MASTER_KEY") or "").strip()
    if not explicit:
        raise VaultKeyConfigurationError("VAULT_MASTER_KEY není nastaven.")
    return hashlib.sha256(b"OMNIS_VAULT_KEK_EXPLICIT_v1|" + explicit.encode("utf-8")).digest()


def validate_vault_master_key_for_startup() -> str:
    """Fail-closed startup validace KEK a přítomnosti AES-256-GCM před přijetím provozu."""
    if not _HAS_AESGCM or AESGCM is None:
        raise VaultKeyConfigurationError(
            "CRITICAL: Balík 'cryptography' (AES-256-GCM) není dostupný; CTR fallback je zakázán."
        )
    version, key_bytes = _resolve_master_key_bytes()
    if len(key_bytes) != REQUIRED_KEY_BYTES:
        raise VaultKeyConfigurationError("VAULT_MASTER_KEY musí mít přesně 32 bajtů.")
    if _is_production_env() and (os.getenv("VAULT_ALLOW_LEGACY_DECRYPT", "false").lower() in ("1", "true", "yes")):
        logger.warning(
            "VAULT_ALLOW_LEGACY_DECRYPT=true je aktivní v produkci — ponechte zapnuté výhradně po dobu migrace v1 -> v2."
        )
    return version


def is_legacy_token(token: str) -> bool:
    return (token or "").startswith(("v1:gcm:", "v1:ctr:"))


def get_token_key_version(token: str) -> Optional[str]:
    parts = (token or "").split(":")
    if len(parts) == 5 and parts[0] == "v2" and parts[1] == "gcm":
        return parts[2]
    return None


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


def encrypt_secret(plaintext: str, *, aad: str, key_version: Optional[str] = None) -> str:
    """
    Zašifruje řetězec výhradně pomocí AES-256-GCM (v2 formát) s unikátním 12B nonce a povinným AAD.
    Formát: `v2:gcm:<key_version>:<nonce_b64url>:<ciphertext_and_tag_b64url>`.
    """
    if not _HAS_AESGCM or AESGCM is None:
        raise VaultKeyConfigurationError(
            "K šifrování secret_vault je vyžadován balík 'cryptography' (AES-256-GCM); CTR zápis je zakázán."
        )
    aad_bytes = _require_non_empty_aad(aad)
    raw_bytes = (plaintext or "").encode("utf-8")
    ver, kek = _resolve_master_key_bytes(key_version=key_version)
    nonce = os.urandom(GCM_NONCE_BYTES)
    ct = AESGCM(kek).encrypt(nonce, raw_bytes, aad_bytes)
    return (
        f"v2:gcm:{ver}:"
        + base64.urlsafe_b64encode(nonce).decode("ascii")
        + ":"
        + base64.urlsafe_b64encode(ct).decode("ascii")
    )


def _legacy_decrypt_enabled(allow_legacy: Optional[bool]) -> bool:
    if allow_legacy is not None:
        return bool(allow_legacy)
    return os.getenv("VAULT_ALLOW_LEGACY_DECRYPT", "false").strip().lower() in ("1", "true", "yes")


def decrypt_secret(
    token: str,
    *,
    aad: str,
    allow_legacy: Optional[bool] = None,
    allow_legacy_derived_kek: bool = False,
) -> str:
    """
    Dešifruje záznam ze `secret_vault`.
    - `v2:gcm:<ver>:<nonce>:<ct>`: vyžaduje povinné `aad`; InvalidTag vyhodí výjimku okamžitě (bez fallbacku!).
    - `v1:gcm:` / `v1:ctr:`: povoleno výhradně při `allow_legacy=True` pro řízenou migraci.
    """
    if not token:
        return ""
    parts = token.split(":")

    # Kanonický v2 formát (AES-256-GCM + key_version + povinné AAD)
    if len(parts) == 5 and parts[0] == "v2" and parts[1] == "gcm":
        if not _HAS_AESGCM or AESGCM is None:
            raise VaultKeyConfigurationError("K dešifrování v2:gcm záznamu je vyžadován balík 'cryptography'.")
        aad_bytes = _require_non_empty_aad(aad)
        ver = parts[2]
        _, kek = _resolve_master_key_bytes(key_version=ver)
        try:
            nonce = base64.urlsafe_b64decode(parts[3].encode("ascii"))
            ct = base64.urlsafe_b64decode(parts[4].encode("ascii"))
        except (binascii.Error, ValueError, UnicodeEncodeError) as exc:
            raise VaultCryptoError("Poškozené Base64 kódování v2:gcm záznamu.") from exc
        if len(nonce) != GCM_NONCE_BYTES:
            raise VaultCryptoError("Neplatná délka GCM nonce (očekáváno 12 bajtů).")
        try:
            return AESGCM(kek).decrypt(nonce, ct, aad_bytes).decode("utf-8")
        except InvalidTag as exc:
            raise VaultCryptoError("Selhala kryptografická kontrola integrity AES-256-GCM (InvalidTag).") from exc

    # Legacy v1 formáty (výchozí vypnuto — žádný tichý fallback při selhání v2 GCM!)
    if parts[0] == "v1" and parts[1] in ("gcm", "ctr"):
        if not _legacy_decrypt_enabled(allow_legacy):
            raise VaultCryptoError(
                "Legacy v1 záznam v secret_vault je zakázán (VAULT_ALLOW_LEGACY_DECRYPT=false). "
                "Spusťte migraci scripts/reencrypt_secret_vault_v2.py."
            )
        legacy_keks = [_resolve_legacy_explicit_kek()]
        if allow_legacy_derived_kek:
            legacy_keks.append(_resolve_legacy_derived_kek())

        if parts[1] == "gcm" and len(parts) == 4:
            if not _HAS_AESGCM or AESGCM is None:
                raise VaultKeyConfigurationError("K dešifrování v1:gcm záznamu je vyžadován balík 'cryptography'.")
            try:
                nonce = base64.urlsafe_b64decode(parts[2].encode("ascii"))
                ct = base64.urlsafe_b64decode(parts[3].encode("ascii"))
            except (binascii.Error, ValueError, UnicodeEncodeError) as exc:
                raise VaultCryptoError("Poškozené Base64 kódování v1:gcm záznamu.") from exc
            last_err: Optional[Exception] = None
            for candidate_kek in legacy_keks:
                try:
                    return AESGCM(candidate_kek).decrypt(nonce, ct, None).decode("utf-8")
                except InvalidTag as exc:
                    last_err = exc
            raise VaultCryptoError("Selhala kontrola integrity legacy v1:gcm záznamu.") from last_err

        if parts[1] == "ctr" and len(parts) == 5:
            try:
                nonce = base64.urlsafe_b64decode(parts[2].encode("ascii"))
                ct = base64.urlsafe_b64decode(parts[3].encode("ascii"))
                mac = base64.urlsafe_b64decode(parts[4].encode("ascii"))
            except (binascii.Error, ValueError, UnicodeEncodeError) as exc:
                raise VaultCryptoError("Poškozené Base64 kódování v1:ctr záznamu.") from exc
            for candidate_kek in legacy_keks:
                enc_key = hmac.new(candidate_kek, b"enc", hashlib.sha256).digest()
                mac_key = hmac.new(candidate_kek, b"mac", hashlib.sha256).digest()
                expected_mac = hmac.new(mac_key, b"v1:ctr:" + nonce + ct, hashlib.sha256).digest()
                if hmac.compare_digest(mac, expected_mac):
                    return _xor_keystream(enc_key, nonce, ct).decode("utf-8")
            raise VaultCryptoError("Selhala kontrola integrity legacy v1:ctr záznamu.")

    raise VaultCryptoError("Nepodporovaný nebo poškozený formát šifrovaného záznamu v trezoru.")


def reencrypt_legacy_token_to_v2(
    token: str,
    *,
    provider: str,
    entry_id: str,
    target_key_version: Optional[str] = None,
    allow_legacy_derived_kek: bool = False,
) -> str:
    """
    Idempotentně převede legacy `v1:gcm:` / `v1:ctr:` token na kanonický `v2:gcm:<ver>` s AAD.
    Před vrácením ověří zpětné dešifrování s `allow_legacy=False`.
    """
    aad = build_vault_aad(provider=provider, entry_id=entry_id)
    if not is_legacy_token(token):
        # Ověření integrity stávajícího v2 tokenu před případnou rotací klíče
        plain = decrypt_secret(token, aad=aad, allow_legacy=False)
        active_ver = (target_key_version or _active_key_version()).strip()
        if get_token_key_version(token) == active_ver:
            return token
    else:
        plain = decrypt_secret(
            token,
            aad=aad,
            allow_legacy=True,
            allow_legacy_derived_kek=allow_legacy_derived_kek,
        )
    upgraded = encrypt_secret(plain, aad=aad, key_version=target_key_version)
    verified = decrypt_secret(upgraded, aad=aad, allow_legacy=False)
    if not hmac.compare_digest(verified, plain):
        raise VaultCryptoError("Round-trip verifikace po re-šifrování selhala.")
    return upgraded
