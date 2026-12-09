"""
O.M.N.I.S. Backend Authorization & Strategy Pattern Module.
Implements the Strategy Pattern and Extract Method techniques to maintain
cyclomatic complexity strictly below 3 across all auth and policy checks.
"""

from __future__ import annotations

import hashlib
import hmac
import os
from abc import ABC, abstractmethod
from enum import Enum
from typing import Dict, Optional, Set


class UserRole(str, Enum):
    ADMIN_OPERATOR = "ADMIN_OPERATOR"
    STANDARD_USER = "STANDARD_USER"
    AUDITOR = "AUDITOR"


class SystemPermission(str, Enum):
    ACCESS_SYSTEM_ACTIONS = "ACCESS_SYSTEM_ACTIONS"
    ACCESS_DEV_DIAGNOSTIC = "ACCESS_DEV_DIAGNOSTIC"
    MODIFY_SYSTEM_STATE = "MODIFY_SYSTEM_STATE"
    EXECUTE_DATA_SYNC = "EXECUTE_DATA_SYNC"
    AUDIT_GOVERNANCE = "AUDIT_GOVERNANCE"
    ACCESS_KNOWLEDGE_BASE = "ACCESS_KNOWLEDGE_BASE"
    ACCESS_TELEMETRY = "ACCESS_TELEMETRY"


def _verify_sha256_secret(
    secret: str,
    env_var_name: str,
    configured_hashes: Optional[Set[str]] = None,
) -> bool:
    """Fail-closed konstanto-časové ověření tajného klíče proti SHA-256 hashům."""
    if not secret or not secret.strip():
        return False
    if configured_hashes is not None:
        allowed_hashes = {h.strip().lower() for h in configured_hashes if h.strip()}
    else:
        raw = os.getenv(env_var_name, "")
        allowed_hashes = {h.strip().lower() for h in raw.split(",") if h.strip()}
    if not allowed_hashes:
        return False
    candidate_hash = hashlib.sha256(secret.strip().encode("utf-8")).hexdigest().lower()
    return any(hmac.compare_digest(candidate_hash, expected) for expected in allowed_hashes)


class UserAuthorizationStrategy(ABC):
    """
    Polymorphic Strategy Interface for authorization.
    Eliminates cascaded if-else conditionals.
    """

    @property
    @abstractmethod
    def role(self) -> UserRole:
        pass

    @property
    @abstractmethod
    def max_concurrent_transactions(self) -> int:
        pass

    @abstractmethod
    def has_permission(self, permission: SystemPermission) -> bool:
        pass

    @abstractmethod
    def can_access_system_actions(self) -> bool:
        pass

    @abstractmethod
    def can_access_dev_diagnostic(self) -> bool:
        pass

    @abstractmethod
    def can_modify_system_state(self) -> bool:
        pass

    @abstractmethod
    def can_execute_transaction(self, transaction_type: str) -> bool:
        pass

    @abstractmethod
    def validate_credentials(self, secret: str) -> bool:
        pass

    @abstractmethod
    def get_allowed_endpoints(self) -> Set[str]:
        pass


class AdminOperatorStrategy(UserAuthorizationStrategy):
    """Admin / Operator Strategy - Full privileges."""

    def __init__(self, configured_secret_hashes: Optional[Set[str]] = None):
        self._configured_secret_hashes = configured_secret_hashes

    @property
    def role(self) -> UserRole:
        return UserRole.ADMIN_OPERATOR

    @property
    def max_concurrent_transactions(self) -> int:
        return 10

    _allowed_endpoints: Set[str] = {
        "/api/admin/diagnostics",
        "/api/admin/sync",
        "/api/admin/resilience",
        "/api/admin/governance",
        "/api/dev/token-telemetry",
        "/api/dev/reset-tokens",
        "/api/query",
    }

    def has_permission(self, permission: SystemPermission) -> bool:
        return True

    def can_access_system_actions(self) -> bool:
        return True

    def can_access_dev_diagnostic(self) -> bool:
        return True

    def can_modify_system_state(self) -> bool:
        return True

    def can_execute_transaction(self, transaction_type: str) -> bool:
        return True

    def validate_credentials(self, secret: str) -> bool:
        return _verify_sha256_secret(
            secret,
            "OMNIS_ADMIN_SECRET_HASHES",
            self._configured_secret_hashes,
        )

    def get_allowed_endpoints(self) -> Set[str]:
        return self._allowed_endpoints


class StandardUserStrategy(UserAuthorizationStrategy):
    """Standard User Strategy - Limited to query and knowledge base."""

    def __init__(self, configured_secret_hashes: Optional[Set[str]] = None):
        self._configured_secret_hashes = configured_secret_hashes

    @property
    def role(self) -> UserRole:
        return UserRole.STANDARD_USER

    @property
    def max_concurrent_transactions(self) -> int:
        return 3

    _allowed_endpoints: Set[str] = {
        "/api/query",
        "/api/feedback",
        "/api/memory",
        "/api/conversations",
    }

    _permitted_transactions: Set[str] = {
        "db_connectivity_test",
        "chat_inference",
        "query_memory",
    }

    def has_permission(self, permission: SystemPermission) -> bool:
        return permission in {
            SystemPermission.ACCESS_KNOWLEDGE_BASE,
            SystemPermission.ACCESS_TELEMETRY,
        }

    def can_access_system_actions(self) -> bool:
        return False

    def can_access_dev_diagnostic(self) -> bool:
        return False

    def can_modify_system_state(self) -> bool:
        return False

    def can_execute_transaction(self, transaction_type: str) -> bool:
        return transaction_type in self._permitted_transactions

    def validate_credentials(self, secret: str) -> bool:
        return _verify_sha256_secret(
            secret,
            "OMNIS_USER_SECRET_HASHES",
            self._configured_secret_hashes,
        )

    def get_allowed_endpoints(self) -> Set[str]:
        return self._allowed_endpoints


class AuditorStrategy(UserAuthorizationStrategy):
    """Auditor Strategy - Focus on compliance and read-only telemetry."""

    def __init__(self, configured_secret_hashes: Optional[Set[str]] = None):
        self._configured_secret_hashes = configured_secret_hashes

    @property
    def role(self) -> UserRole:
        return UserRole.AUDITOR

    @property
    def max_concurrent_transactions(self) -> int:
        return 5

    _allowed_endpoints: Set[str] = {
        "/api/admin/governance",
        "/api/dev/token-telemetry",
        "/api/query",
    }

    def has_permission(self, permission: SystemPermission) -> bool:
        return permission in {
            SystemPermission.AUDIT_GOVERNANCE,
            SystemPermission.ACCESS_TELEMETRY,
            SystemPermission.ACCESS_KNOWLEDGE_BASE,
        }

    def can_access_system_actions(self) -> bool:
        return False

    def can_access_dev_diagnostic(self) -> bool:
        return True

    def can_modify_system_state(self) -> bool:
        return False

    def can_execute_transaction(self, transaction_type: str) -> bool:
        return transaction_type in {"ai_governance_export", "db_connectivity_test"}

    def validate_credentials(self, secret: str) -> bool:
        return _verify_sha256_secret(
            secret,
            "OMNIS_AUDITOR_SECRET_HASHES",
            self._configured_secret_hashes,
        )

    def get_allowed_endpoints(self) -> Set[str]:
        return self._allowed_endpoints


class StrategyRegistry:
    """Strategy registry providing O(1) lookup with CC = 1."""

    _strategies: Dict[UserRole, UserAuthorizationStrategy] = {
        UserRole.ADMIN_OPERATOR: AdminOperatorStrategy(),
        UserRole.STANDARD_USER: StandardUserStrategy(),
        UserRole.AUDITOR: AuditorStrategy(),
    }

    @classmethod
    def get_strategy(cls, role: UserRole) -> UserAuthorizationStrategy:
        return cls._strategies.get(role, cls._strategies[UserRole.STANDARD_USER])
