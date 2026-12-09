"""
O.M.N.I.S. Alembic Migration Environment (Async SQLAlchemy + Programmatic Connection Support).
"""

from __future__ import annotations

import asyncio
import os
from logging.config import fileConfig

from alembic import context
from sqlalchemy import pool
from sqlalchemy.engine import Connection
from sqlalchemy.ext.asyncio import async_engine_from_config

from backend.models import Base

config = context.config

if config.config_file_name is not None:
    fileConfig(config.config_file_name)

target_metadata = Base.metadata


def _normalize_async_url(raw_url: str) -> str:
    url = raw_url.strip()
    if url.startswith("postgresql://"):
        return url.replace("postgresql://", "postgresql+asyncpg://", 1)
    if url.startswith("postgres://"):
        return url.replace("postgres://", "postgresql+asyncpg://", 1)
    return url


def _resolve_sqlalchemy_url() -> str:
    env_url = (os.getenv("DATABASE_URL") or os.getenv("OMNIS_DATABASE_URL") or "").strip()
    if env_url:
        return _normalize_async_url(env_url)
    ini_url = (config.get_main_option("sqlalchemy.url") or "").strip()
    if ini_url:
        return _normalize_async_url(ini_url)
    raise RuntimeError(
        "DATABASE_URL není nastaveno; Alembic vyžaduje explicitní databázovou URL."
    )


def run_migrations_offline() -> None:
    """Spustí migrace v offline režimu (generování SQL bez aktivního připojení)."""
    url = _resolve_sqlalchemy_url()
    context.configure(
        url=url,
        target_metadata=target_metadata,
        literal_binds=True,
        dialect_opts={"paramstyle": "named"},
        compare_type=True,
    )

    with context.begin_transaction():
        context.run_migrations()


def do_run_migrations(connection: Connection) -> None:
    context.configure(
        connection=connection,
        target_metadata=target_metadata,
        compare_type=True,
    )

    with context.begin_transaction():
        context.run_migrations()


async def run_async_migrations() -> None:
    """Spustí migrace v online režimu pomocí AsyncEngine."""
    configuration = config.get_section(config.config_ini_section, {})
    configuration["sqlalchemy.url"] = _resolve_sqlalchemy_url()

    connectable = async_engine_from_config(
        configuration,
        prefix="sqlalchemy.",
        poolclass=pool.NullPool,
    )

    async with connectable.connect() as connection:
        await connection.run_sync(do_run_migrations)

    await connectable.dispose()


def run_migrations_online() -> None:
    """Spustí online migrace buď přes předané spojení, nebo přes novou async smyčku."""
    provided_connection = config.attributes.get("connection")
    if provided_connection is not None:
        do_run_migrations(provided_connection)
        return

    asyncio.run(run_async_migrations())


if context.is_offline_mode():
    run_migrations_offline()
else:
    run_migrations_online()
