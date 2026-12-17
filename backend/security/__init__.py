"""
OMNIS by Suseto — Security & Cryptographic Subsystem Exports
"""

from backend.security.in_memory_store import (
    fs_delete_doc,
    fs_find_one,
    fs_get_doc,
    fs_list_collection,
    fs_set_doc,
    store_delete_doc,
    store_find_one,
    store_get_doc,
    store_list_collection,
    store_set_doc,
)

from backend.security.gateway_guard import AuthenticatedCaller, verify_omnis_auth
from backend.security.auth_utils import (
    ACCESS_TOKEN_EXPIRE_MINUTES,
    ALGORITHM,
    SECRET_KEY,
    create_access_token,
    decode_access_token,
    get_password_hash,
    pwd_context,
    verify_password,
)
from backend.security.kms_signer import KmsSignatureEnvelope, sign_audit_digest_with_kms
from backend.security.sanitizer import SanitizedPromptResult, sanitize_prompt
from backend.security.zk_ledger_service import (
    LedgerAppendRecord,
    LedgerVerificationResult,
    ZkAuditLedgerService,
)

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
