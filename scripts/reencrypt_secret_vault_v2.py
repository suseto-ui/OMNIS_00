#!/usr/bin/env python3
"""
Idempotentní skript pro řízenou migraci existujících záznamů `public.secret_vault`
z legacy formátu (`v1:gcm:` bez AAD / `v1:ctr:`) na kanonický `v2:gcm:<key_version>`
s povinným AAD svázaným výhradně na neměnné sloupce (`provider`, `id`).

Použití:
  python3 scripts/reencrypt_secret_vault_v2.py --dry-run
  python3 scripts/reencrypt_secret_vault_v2.py --apply [--allow-legacy-derived-kek]

Výstup nikdy nevypisuje hodnoty dešifrovaných klíčů.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import os
import pathlib
import sys
from typing import Any, Dict

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from backend.security.vault_crypto import (  # noqa: E402
    _resolve_legacy_derived_kek,
    _resolve_master_key_bytes,
    build_vault_aad,
    decrypt_secret,
    get_token_key_version,
    is_legacy_token,
    reencrypt_legacy_token_to_v2,
    validate_vault_master_key_for_startup,
)


async def _migrate_vault_rows(
    *,
    apply_changes: bool,
    allow_legacy_derived_kek: bool,
    target_key_version: str | None,
) -> Dict[str, Any]:
    from sqlalchemy import select, text
    from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

    import backend.database as db_module
    from backend.database import create_maintenance_async_engine, init_db
    from backend.models import SecretVaultEntry

    active_ver = validate_vault_master_key_for_startup()
    effective_target_ver = target_key_version or active_ver

    if allow_legacy_derived_kek:
        _, new_kek_bytes = _resolve_master_key_bytes(effective_target_ver)
        legacy_derived_kek_bytes = _resolve_legacy_derived_kek()
        if new_kek_bytes == legacy_derived_kek_bytes:
            raise RuntimeError(
                "CRITICAL: Dekódované 32B bajty VAULT_MASTER_KEY nesmí být shodné s legacy derived KEK."
            )

    await init_db()
    if db_module.async_session_factory is None:
        raise RuntimeError("async_session_factory není inicializována.")

    maint_engine = None
    session_factory = db_module.async_session_factory
    if db_module.DATABASE_URL and "postgresql" in db_module.DATABASE_URL:
        maint_engine = create_maintenance_async_engine(
            db_module.DATABASE_URL,
            application_name="omnis_vault_reencrypt_v2",
        )
        session_factory = async_sessionmaker(maint_engine, class_=AsyncSession, expire_on_commit=False)

    stats: Dict[str, Any] = {
        "mode": "apply" if apply_changes else "dry_run",
        "target_key_version": effective_target_ver,
        "total": 0,
        "already_v2_current": 0,
        "v2_rotate_needed": 0,
        "legacy_v1_gcm": 0,
        "legacy_v1_ctr": 0,
        "migrated": 0,
        "failed": 0,
    }

    try:
        async with session_factory() as session:
            stmt = select(SecretVaultEntry)
            if apply_changes:
                if maint_engine is not None:
                    await session.execute(text("SET LOCAL lock_timeout = '5s'"))
                stmt = stmt.with_for_update()
            res = await session.execute(stmt)
            entries = list(res.scalars().all())
            stats["total"] = len(entries)

            for entry in entries:
                token = str(entry.encrypted_value or "")
                aad = build_vault_aad(provider=str(entry.provider), entry_id=str(entry.id))
                try:
                    if token.startswith("v1:gcm:"):
                        stats["legacy_v1_gcm"] += 1
                    elif token.startswith("v1:ctr:"):
                        stats["legacy_v1_ctr"] += 1
                    elif get_token_key_version(token) == effective_target_ver:
                        decrypt_secret(token, aad=aad, allow_legacy=False)
                        stats["already_v2_current"] += 1
                        continue
                    elif token.startswith("v2:gcm:"):
                        stats["v2_rotate_needed"] += 1

                    if not apply_changes:
                        if is_legacy_token(token):
                            decrypt_secret(
                                token,
                                aad=aad,
                                allow_legacy=True,
                                allow_legacy_derived_kek=allow_legacy_derived_kek,
                            )
                        else:
                            decrypt_secret(token, aad=aad, allow_legacy=False)
                        continue

                    upgraded = reencrypt_legacy_token_to_v2(
                        token,
                        provider=str(entry.provider),
                        entry_id=str(entry.id),
                        target_key_version=effective_target_ver,
                        allow_legacy_derived_kek=allow_legacy_derived_kek,
                    )
                    entry.encrypted_value = upgraded
                    entry.rotated_by = "reencrypt_v2_migration"
                    stats["migrated"] += 1
                except Exception as exc:
                    stats["failed"] += 1
                    print(
                        f"ERROR: slot_id={entry.id} provider={entry.provider} selhal: {exc}",
                        file=sys.stderr,
                    )

            if apply_changes:
                if stats["failed"] > 0:
                    await session.rollback()
                    raise RuntimeError(f"Migrace zrušena (rollback), selhalo řádků: {stats['failed']}")
                await session.commit()
    finally:
        if maint_engine is not None:
            await maint_engine.dispose()

    return stats


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Idempotent secret_vault v1 -> v2 (AES-256-GCM + AAD) re-encryption.")
    mode_group = parser.add_mutually_exclusive_group()
    mode_group.add_argument("--dry-run", action="store_true", help="Inspect and verify without writing (default).")
    mode_group.add_argument("--apply", action="store_true", help="Re-encrypt verified rows atomically after DB backup.")
    parser.add_argument("--target-key-version", default=None, help="Target key version (default: VAULT_ACTIVE_KEY_VERSION).")
    parser.add_argument(
        "--allow-legacy-derived-kek",
        action="store_true",
        help="Allow reading v1 rows originally encrypted with SECRET_KEY-derived KEK.",
    )
    args = parser.parse_args(argv)

    result = asyncio.run(
        _migrate_vault_rows(
            apply_changes=bool(args.apply),
            allow_legacy_derived_kek=bool(args.allow_legacy_derived_kek),
            target_key_version=args.target_key_version,
        )
    )
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if result["failed"] == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
