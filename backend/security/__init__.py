"""
OMNIS by Suseto — Security & Cryptographic Subsystem Exports
"""

import importlib
from typing import Any

_LAZY_EXPORTS = {
    "fs_delete_doc": "backend.security.in_memory_store",
    "fs_find_one": "backend.security.in_memory_store",
    "fs_get_doc": "backend.security.in_memory_store",
    "fs_list_collection": "backend.security.in_memory_store",
    "fs_set_doc": "backend.security.in_memory_store",
    "store_delete_doc": "backend.security.in_memory_store",
    "store_find_one": "backend.security.in_memory_store",
    "store_get_doc": "backend.security.in_memory_store",
    "store_list_collection": "backend.security.in_memory_store",
    "store_set_doc": "backend.security.in_memory_store",
    "AuthenticatedCaller": "backend.security.gateway_guard",
    "verify_omnis_auth": "backend.security.gateway_guard",
    "ACCESS_TOKEN_EXPIRE_MINUTES": "backend.security.auth_utils",
    "ALGORITHM": "backend.security.auth_utils",
    "SECRET_KEY": "backend.security.auth_utils",
    "create_access_token": "backend.security.auth_utils",
    "decode_access_token": "backend.security.auth_utils",
    "get_password_hash": "backend.security.auth_utils",
    "pwd_context": "backend.security.auth_utils",
    "verify_password": "backend.security.auth_utils",
    "KmsSignatureEnvelope": "backend.security.kms_signer",
    "sign_audit_digest_with_kms": "backend.security.kms_signer",
    "SanitizedPromptResult": "backend.security.sanitizer",
    "sanitize_prompt": "backend.security.sanitizer",
    "LedgerAppendRecord": "backend.security.zk_ledger_service",
    "LedgerVerificationResult": "backend.security.zk_ledger_service",
    "ZkAuditLedgerService": "backend.security.zk_ledger_service",
}


def __getattr__(name: str) -> Any:
    module_path = _LAZY_EXPORTS.get(name)
    if module_path is None:
        raise AttributeError(f"module {__name__!r} has no attribute {name!r}")
    module = importlib.import_module(module_path)
    value = getattr(module, name)
    globals()[name] = value
    return value


def __dir__() -> list[str]:
    return sorted(set(globals().keys()) | set(_LAZY_EXPORTS.keys()))


__all__ = [
    "ACCESS_TOKEN_EXPIRE_MINUTES",
    "ALGORITHM",
    "AuthenticatedCaller",
    "KmsSignatureEnvelope",
    "LedgerAppendRecord",
    "LedgerVerificationResult",
    "SECRET_KEY",
    "SanitizedPromptResult",
    "ZkAuditLedgerService",
    "create_access_token",
    "decode_access_token",
    "get_password_hash",
    "pwd_context",
    "sanitize_prompt",
    "sign_audit_digest_with_kms",
    "verify_omnis_auth",
    "verify_password",
    "store_get_doc",
    "store_set_doc",
    "store_delete_doc",
    "store_list_collection",
    "store_find_one",
    "fs_get_doc",
    "fs_set_doc",
    "fs_delete_doc",
    "fs_list_collection",
    "fs_find_one",
]
