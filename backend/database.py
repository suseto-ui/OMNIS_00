from __future__ import annotations

import asyncio
import hashlib
import logging
import math
import os
import ssl
from pathlib import Path
from typing import Any, AsyncGenerator, Awaitable, Callable, Dict, Iterable, List, Optional, TypeVar

from sqlalchemy import event, text
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession, async_sessionmaker, create_async_engine

from backend.config import is_production_env
from backend.pg_ssl import build_pg_ssl_context
from backend.security.env_secrets import get_secret

logger = logging.getLogger("omnis.db")

_SUPPORTED_DB_SCHEMES = (
    "sqlite",
    "postgresql://",
    "postgresql+asyncpg://",
    "postgresql+psycopg://",
    "postgres://",
)


class DatabaseUnavailableError(RuntimeError):
    """Vyvoláno při nedostupné databázi v produkčním režimu (fail-closed -> HTTP 503)."""


def _resolve_env_value(key: str) -> str:
    live = os.getenv(key)
    if live is not None and live.strip():
        return live.strip()
    return (get_secret(key) or "").strip()


def _normalize_async_db_url(raw_url: str) -> str:
    url = raw_url.strip()
    if url.startswith("sqlite+aiosqlite://"):
        return url
    if url.startswith("sqlite:///"):
        return url.replace("sqlite:///", "sqlite+aiosqlite:///", 1)
    if url.startswith("sqlite://"):
        return url.replace("sqlite://", "sqlite+aiosqlite://", 1)
    if url.startswith("postgresql+asyncpg://") or url.startswith("postgresql+psycopg://"):
        return url
    if url.startswith("postgresql://"):
        return url.replace("postgresql://", "postgresql+asyncpg://", 1)
    if url.startswith("postgres://"):
        return url.replace("postgres://", "postgresql+asyncpg://", 1)
    return url


def _is_production(env_override: Optional[str] = None) -> bool:
    return is_production_env(env_override)


class _QueryResult:
    def __init__(self, rows: Optional[Iterable] = None):
        self._rows = list(rows or [])

    def scalar_one_or_none(self):
        return self._rows[0] if self._rows else None

    def all(self):
        return list(self._rows)

    def scalars(self):
        return self

    def __iter__(self):
        return iter(self._rows)


class _MockSession:
    def __init__(self) -> None:
        if _is_production():
            raise DatabaseUnavailableError(
                "CRITICAL: _MockSession is strictly prohibited when ENV=production."
            )

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, tb):
        return False

    def add(self, obj):
        return None

    def add_all(self, objs):
        return None

    async def commit(self):
        return None

    async def rollback(self):
        return None

    async def flush(self):
        return None

    async def get(self, model, ident):
        return None

    async def execute(self, *args, **kwargs):
        return _QueryResult()

    async def merge(self, obj):
        return obj

    async def delete(self, obj):
        return None

    async def refresh(self, obj):
        return None

    async def close(self):
        return None

    def __getattr__(self, name):
        return None


class _NullSessionFactory:
    def __call__(self):
        if _is_production():
            raise DatabaseUnavailableError(
                "CRITICAL: _NullSessionFactory is strictly prohibited when ENV=production."
            )
        return _MockSession()


def is_mock_session(session: Any) -> bool:
    """Vrací True, pokud SQLAlchemy běží bez připojené SQL databáze (pouze mimo produkci)."""
    return isinstance(session, _MockSession)


class _SyncMockSession:
    def __init__(self) -> None:
        if _is_production():
            raise DatabaseUnavailableError(
                "CRITICAL: _SyncMockSession is strictly prohibited when ENV=production."
            )

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False

    def query(self, *args, **kwargs):
        return _QueryResult()

    def add(self, *args, **kwargs):
        pass

    def commit(self):
        pass

    def rollback(self):
        pass


def SessionLocal():
    if _is_production():
        raise DatabaseUnavailableError(
            "CRITICAL: Synchronous mock SessionLocal is prohibited when ENV=production."
        )
    return _SyncMockSession()


DATABASE_URL: Optional[str] = None
AUDIT_DATABASE_URL: Optional[str] = None
engine: Optional[AsyncEngine] = None
async_session_factory: Any = None
audit_engine: Optional[AsyncEngine] = None
audit_session_factory: Any = None


# build_pg_ssl_context is defined in backend.pg_ssl and re-exported here for backwards compatibility.


def _read_bounded_int_env(name: str, default: int, *, min_value: int = 1, max_value: int = 50) -> int:
    raw = os.getenv(name)
    if raw is None or not raw.strip():
        return default
    try:
        parsed = int(raw.strip())
    except ValueError:
        logger.warning("Invalid integer for %s=%r; using default=%d", name, raw, default)
        return default
    return max(min_value, min(max_value, parsed))


def _build_engine_kwargs(
    url: str,
    *,
    pool_size_env: str = "DB_POOL_SIZE",
    max_overflow_env: str = "DB_MAX_OVERFLOW",
    default_pool_size: int = 3,
    default_max_overflow: int = 2,
    application_name: str = "omnis_api_worker",
    command_timeout_sec: Optional[float] = 30.0,
    use_env_command_timeout: bool = True,
) -> Dict[str, Any]:
    """
    Rozpočet spojení pro Gunicorn --workers 4 vůči PG17 max_connections=100:
      - primary engine: 4 * (3 + 2) = 20 spojení max
      - audit engine:   4 * (1 + 1) =  8 spojení max
      - LISTEN (omnis_graph_invalidated / omnis_breaker_updated): dedikovaná asyncpg spojení mimo pool
      - ElectricSQL 1.8.1: ELECTRIC_DB_POOL_SIZE=10 (docker-compose.yml) -> celkem ~42-46 << 100
    (Původních pool_size=10, max_overflow=10 na worker by dalo až 80 primárních + 80 auditních = 160 > 100.)
    """
    engine_kwargs: Dict[str, Any] = {
        "echo": False,
        "pool_pre_ping": True,
        "pool_recycle": 300,
    }
    if "sqlite" not in url:
        engine_kwargs["pool_size"] = _read_bounded_int_env(pool_size_env, default_pool_size, min_value=1, max_value=20)
        engine_kwargs["max_overflow"] = _read_bounded_int_env(max_overflow_env, default_max_overflow, min_value=0, max_value=20)
        engine_kwargs["pool_timeout"] = _read_bounded_int_env("DB_POOL_TIMEOUT_SEC", 30, min_value=5, max_value=120)

        connect_args: Dict[str, Any] = {}
        ssl_ctx = build_pg_ssl_context(url)
        if ssl_ctx is not None:
            connect_args["ssl"] = ssl_ctx
        if "asyncpg" in url:
            if command_timeout_sec is not None:
                effective_timeout = (
                    float(_read_bounded_int_env("DB_COMMAND_TIMEOUT_SEC", int(command_timeout_sec), min_value=5, max_value=120))
                    if use_env_command_timeout
                    else float(command_timeout_sec)
                )
                connect_args["command_timeout"] = effective_timeout
            connect_args["server_settings"] = {
                "application_name": application_name,
                "tcp_keepalives_idle": "30",
                "tcp_keepalives_interval": "10",
                "tcp_keepalives_count": "3",
            }
        elif "psycopg" in url:
            connect_args["keepalives"] = 1
            connect_args["keepalives_idle"] = 30
            connect_args["keepalives_interval"] = 10
            connect_args["keepalives_count"] = 3
            connect_args["application_name"] = application_name
        if connect_args:
            engine_kwargs["connect_args"] = connect_args
    return engine_kwargs


def create_maintenance_async_engine(
    raw_url: str,
    *,
    application_name: str = "omnis_maintenance",
) -> AsyncEngine:
    """
    Dedikovaný single-connection engine pro Alembic DDL (např. HNSW CREATE INDEX CONCURRENTLY)
    a hromadnou migraci `reencrypt_secret_vault_v2.py` BEZ 30s `asyncpg` command_timeout limitu.
    """
    norm_url = normalize_async_database_url(raw_url)
    kwargs = _build_engine_kwargs(
        norm_url,
        default_pool_size=1,
        default_max_overflow=0,
        application_name=application_name,
        command_timeout_sec=None,
        use_env_command_timeout=False,
    )
    if "sqlite" not in norm_url:
        kwargs["pool_size"] = 1
        kwargs["max_overflow"] = 0
    return create_async_engine(norm_url, **kwargs)


def _attach_sqlite_foreign_keys_pragma(target_engine: AsyncEngine, url: str) -> None:
    if "sqlite" not in url:
        return

    @event.listens_for(target_engine.sync_engine, "connect")
    def _enable_sqlite_foreign_keys(dbapi_connection: Any, _connection_record: Any) -> None:
        cursor = dbapi_connection.cursor()
        cursor.execute("PRAGMA foreign_keys=ON;")
        cursor.close()


def configure_database(
    raw_database_url: Optional[str] = None,
    raw_audit_url: Optional[str] = None,
    env: Optional[str] = None,
) -> None:
    """Inicializuje SQLAlchemy async engine. V ENV=production vynucuje fail-fast bez mock fallbacku."""
    global DATABASE_URL, AUDIT_DATABASE_URL, engine, async_session_factory, audit_engine, audit_session_factory

    is_prod = _is_production(env)
    raw_db = (
        raw_database_url
        if raw_database_url is not None
        else (_resolve_env_value("DATABASE_URL") or _resolve_env_value("OMNIS_DATABASE_URL"))
    ).strip()

    DATABASE_URL = None
    engine = None
    async_session_factory = None

    if raw_db.startswith(_SUPPORTED_DB_SCHEMES):
        DATABASE_URL = raw_db
    elif raw_db:
        msg = "Nepodporovaný formát DATABASE_URL."
        if is_prod:
            raise RuntimeError(f"CRITICAL PRODUCTION DB ERROR: {msg}")
        logger.warning("%s Databáze poběží v neprodukčním mock režimu.", msg)
    else:
        if is_prod:
            raise RuntimeError(
                "CRITICAL PRODUCTION DB ERROR: DATABASE_URL není nastaveno; mock fallback je v produkci zakázán."
            )
        logger.info("DATABASE_URL není nastaveno; v neprodukčním režimu se použije mock session.")

    if DATABASE_URL:
        try:
            url = _normalize_async_db_url(DATABASE_URL)
            engine = create_async_engine(url, **_build_engine_kwargs(url))
            _attach_sqlite_foreign_keys_pragma(engine, url)
            async_session_factory = async_sessionmaker(
                bind=engine,
                class_=AsyncSession,
                expire_on_commit=False,
            )
            logger.info("Async SQLAlchemy engine configured successfully.")
        except Exception as exc:
            engine = None
            async_session_factory = None
            if is_prod:
                raise RuntimeError(
                    f"CRITICAL PRODUCTION DB ERROR: Failed to create SQLAlchemy engine: {exc}"
                ) from exc
            logger.error("Failed to create async database engine in non-prod: %s. Falling back to mock.", exc)
            async_session_factory = _NullSessionFactory()
    else:
        async_session_factory = _NullSessionFactory()

    # Audit database engine (least-privilege omnis_audit_append)
    raw_audit = (
        raw_audit_url if raw_audit_url is not None else _resolve_env_value("AUDIT_DATABASE_URL")
    ).strip()
    AUDIT_DATABASE_URL = raw_audit if raw_audit.startswith(_SUPPORTED_DB_SCHEMES) else None
    audit_engine = None
    audit_session_factory = None
    if AUDIT_DATABASE_URL:
        try:
            audit_url = _normalize_async_db_url(AUDIT_DATABASE_URL)
            audit_engine = create_async_engine(
                audit_url,
                **_build_engine_kwargs(
                    audit_url,
                    pool_size_env="AUDIT_DB_POOL_SIZE",
                    max_overflow_env="AUDIT_DB_MAX_OVERFLOW",
                    default_pool_size=1,
                    default_max_overflow=1,
                    application_name="omnis_audit_worker",
                ),
            )
            _attach_sqlite_foreign_keys_pragma(audit_engine, audit_url)
            audit_session_factory = async_sessionmaker(
                bind=audit_engine, class_=AsyncSession, expire_on_commit=False
            )
            logger.info("Least-privilege Audit AsyncEngine configured.")
        except Exception as audit_err:
            if is_prod:
                raise RuntimeError(
                    f"CRITICAL PRODUCTION DB ERROR: Failed to create Audit AsyncEngine: {audit_err}"
                ) from audit_err
            logger.warning("Audit engine fallback to primary DB in non-prod: %s", audit_err)


# Výchozí konfigurace při importu modulu
configure_database()


# Deterministický signed 64-bit ID zámku pro Alembic migrace (nikoli Python hash() — liší se dle PYTHONHASHSEED!).
# POZOR: session-level pg_advisory_lock vyžaduje přímé spojení nebo PgBouncer session pooling
# (nekompatibilní s PgBouncer transaction pooling). V produkci preferujte jednorázový pre-start init krok
# před spuštěním Gunicorn --workers 4; tento zámek slouží jako deterministická fail-safe pojistka.
ALEMBIC_MIGRATION_LOCK_ID: int = int.from_bytes(
    hashlib.blake2b(b"omnis_apex_alembic_migration_lock_v1", digest_size=8).digest(),
    byteorder="big",
    signed=True,
)
DEFAULT_MIGRATION_LOCK_TIMEOUT_SEC: float = float(os.getenv("OMNIS_MIGRATION_LOCK_TIMEOUT_SEC", "60"))

_T = TypeVar("_T")


async def _acquire_pg_advisory_lock(lock_conn: Any, lock_id: int, timeout_sec: float = DEFAULT_MIGRATION_LOCK_TIMEOUT_SEC) -> None:
    """Získá session-level PostgreSQL advisory lock na dedikovaném spojení s ochranou proti nekonečnému čekání."""
    await asyncio.wait_for(
        lock_conn.execute(text("SELECT pg_advisory_lock(:lock_id)"), {"lock_id": int(lock_id)}),
        timeout=max(1.0, float(timeout_sec)),
    )


async def _release_pg_advisory_lock(lock_conn: Any, lock_id: int) -> None:
    """Uvolní session-level PostgreSQL advisory lock na témž fyzickém spojení."""
    await lock_conn.execute(text("SELECT pg_advisory_unlock(:lock_id)"), {"lock_id": int(lock_id)})


async def run_with_advisory_lock(
    lock_conn: Any,
    lock_id: int,
    work: Callable[[], Awaitable[_T]],
    *,
    timeout_sec: float = DEFAULT_MIGRATION_LOCK_TIMEOUT_SEC,
) -> _T:
    """Spustí asynchronní operaci pod session-level pg_advisory_lock a zámek vždy uvolní v finally."""
    acquired = False
    try:
        await _acquire_pg_advisory_lock(lock_conn, lock_id, timeout_sec=timeout_sec)
        acquired = True
        return await work()
    finally:
        if acquired:
            try:
                await asyncio.shield(_release_pg_advisory_lock(lock_conn, lock_id))
            except Exception as unlock_err:
                logger.error("Failed to release PostgreSQL advisory lock %s: %s", lock_id, unlock_err)


def _ensure_pg_alembic_version_width_sync(sync_conn: Any) -> None:
    """Bezpečně rozšíří public.alembic_version.version_num na VARCHAR(64) před 37znakovou revizí 0003."""
    if sync_conn.dialect.name != "postgresql":
        return
    sync_conn.execute(
        text(
            """
            CREATE TABLE IF NOT EXISTS public.alembic_version (
                version_num VARCHAR(64) NOT NULL,
                CONSTRAINT alembic_version_pkc PRIMARY KEY (version_num)
            )
            """
        )
    )
    current_len = sync_conn.execute(
        text(
            """
            SELECT character_maximum_length
              FROM information_schema.columns
             WHERE table_schema = 'public'
               AND table_name = 'alembic_version'
               AND column_name = 'version_num'
            """
        )
    ).scalar_one_or_none()
    if current_len is not None and int(current_len) < 64:
        sync_conn.execute(
            text("ALTER TABLE public.alembic_version ALTER COLUMN version_num TYPE VARCHAR(64)")
        )


def _run_alembic_upgrade_sync(sync_conn: Any) -> None:
    """Deterministicky spustí Alembic migrace na předaném synchronním SQLAlchemy spojení."""
    from alembic import command
    from alembic.config import Config

    _ensure_pg_alembic_version_width_sync(sync_conn)

    repo_root = Path(__file__).resolve().parents[1]
    alembic_ini_path = repo_root / "alembic.ini"
    if not alembic_ini_path.is_file():
        raise RuntimeError(f"CRITICAL: Chybí konfigurační soubor Alembic: {alembic_ini_path}")

    cfg = Config(str(alembic_ini_path))
    cfg.set_main_option("script_location", str(repo_root / "alembic"))
    cfg.attributes["connection"] = sync_conn
    command.upgrade(cfg, "head")


async def _drop_invalid_index_if_present(lock_conn: Any, index_name: str) -> None:
    """Pokud předchozí přerušený `CREATE INDEX CONCURRENTLY` zanechal INVALID index, bezpečně jej před opakováním odstraní."""
    res = await lock_conn.execute(
        text(
            "SELECT pi.indisvalid "
            "FROM pg_index pi "
            "JOIN pg_class idx ON idx.oid = pi.indexrelid "
            "JOIN pg_namespace ns ON ns.oid = idx.relnamespace "
            "WHERE ns.nspname = 'public' AND idx.relname = :idx_name"
        ),
        {"idx_name": index_name},
    )
    row = res.first()
    if row is not None and row[0] is False:
        logger.warning("Dropping INVALID PostgreSQL index public.%s before concurrent rebuild.", index_name)
        await lock_conn.execute(text(f"DROP INDEX CONCURRENTLY IF EXISTS public.{index_name};"))


async def _run_migrations_and_concurrent_indexes(
    lock_conn: Optional[Any],
    *,
    migration_engine: Optional[AsyncEngine] = None,
) -> None:
    target_engine = migration_engine or engine
    assert target_engine is not None
    # Běžné DDL migrace (0001..0007) běží transakčně přes target_engine.begin() (nikoli AUTOCOMMIT)
    # a bez 30s runtime asyncpg command_timeout, pokud je předán maintenance engine.
    async with target_engine.begin() as conn:
        await conn.execute(text("SELECT 1"))
        dialect_name = conn.dialect.name
        if dialect_name != "sqlite":
            ext_res = await conn.execute(
                text("SELECT extname FROM pg_extension WHERE extname IN ('vector', 'age', 'pgcrypto')")
            )
            installed_exts = {row[0] for row in ext_res.fetchall()}
            _allowed_extensions = ("vector", "age", "pgcrypto")
            for ext_name in _allowed_extensions:
                if ext_name not in installed_exts and ext_name in _allowed_extensions:
                    await conn.execute(text(f"CREATE EXTENSION IF NOT EXISTS {ext_name};"))
        await conn.run_sync(_run_alembic_upgrade_sync)

    if target_engine.dialect.name != "sqlite" and lock_conn is not None:
        # CREATE INDEX CONCURRENTLY vyžaduje AUTOCOMMIT mimo transakční blok (témž spojení, které drží session lock).
        concurrent_indexes = (
            (
                "ix_rag_memory_64d_hnsw_cosine",
                "CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_rag_memory_64d_hnsw_cosine "
                "ON rag_memory_64d USING hnsw (embedding vector_cosine_ops) "
                "WITH (m = 16, ef_construction = 128);",
            ),
            (
                "ix_vector_memories_hnsw_64",
                "CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_vector_memories_hnsw_64 "
                "ON vector_memories USING hnsw (embedding_64 vector_cosine_ops) "
                "WITH (m = 16, ef_construction = 64);",
            ),
            (
                "ix_omnis_memory_hnsw_64",
                "CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_omnis_memory_hnsw_64 "
                "ON omnis_memory_records USING hnsw (embedding_64 vector_cosine_ops) "
                "WITH (m = 16, ef_construction = 64);",
            ),
        )
        for idx_name, create_sql in concurrent_indexes:
            await _drop_invalid_index_if_present(lock_conn, idx_name)
            await lock_conn.execute(text(create_sql))


async def verify_database_connection() -> None:
    """Ověří živé spojení s databází pomocí SELECT 1. V produkci při chybě vyvolá DatabaseUnavailableError."""
    if engine is None or async_session_factory is None or isinstance(async_session_factory, _NullSessionFactory):
        raise DatabaseUnavailableError("Database engine is not configured.")
    try:
        async with engine.connect() as conn:
            await conn.execute(text("SELECT 1"))
    except Exception as exc:
        raise DatabaseUnavailableError(f"Database connectivity verification failed: {exc}") from exc


async def init_db() -> None:
    """
    Inicializuje databázové schéma pomocí verzovaných migrací Alembic a ověří spojení.
    Na PostgreSQL drží dedikovaný session-level pg_advisory_lock (deterministický blake2b int64)
    nad týmž AUTOCOMMIT fyzickým spojením po celou dobu migrací i CREATE INDEX CONCURRENTLY.
    V ENV=production jakákoliv chyba okamžitě vyhodí výjimku (fail-closed).
    """
    is_prod = _is_production()
    if engine is None or isinstance(async_session_factory, _NullSessionFactory):
        if is_prod:
            raise RuntimeError(
                "CRITICAL PRODUCTION DB ERROR: Cannot run init_db() without an active SQLAlchemy engine."
            )
        logger.info("Non-production mock database environment: init_db is a no-op.")
        return

    logger.info("Verifying database connectivity and running Alembic migrations...")
    try:
        if engine.dialect.name == "postgresql":
            # Dedikovaný maintenance engine bez 30s asyncpg command_timeout (dlouhé HNSW DDL / advisory lock).
            # V produkci přesto preferujte jednorázový pre-start migrační krok před spuštěním Gunicorn --workers 4.
            maint_engine = create_maintenance_async_engine(DATABASE_URL, application_name="omnis_alembic_lock")
            try:
                async with maint_engine.connect() as raw_lock_conn:
                    lock_conn = await raw_lock_conn.execution_options(isolation_level="AUTOCOMMIT")
                    await lock_conn.execute(text("SELECT set_config('idle_session_timeout', '0', false)"))
                    try:
                        await run_with_advisory_lock(
                            lock_conn,
                            ALEMBIC_MIGRATION_LOCK_ID,
                            lambda: _run_migrations_and_concurrent_indexes(lock_conn, migration_engine=maint_engine),
                            timeout_sec=DEFAULT_MIGRATION_LOCK_TIMEOUT_SEC,
                        )
                    finally:
                        try:
                            await lock_conn.execute(text("RESET idle_session_timeout"))
                        except Exception as reset_err:
                            logger.debug("RESET idle_session_timeout skipped on closed/broken lock connection: %s", reset_err)
            finally:
                await maint_engine.dispose()
        else:
            await _run_migrations_and_concurrent_indexes(None)

        logger.info("Database connectivity verified and Alembic migrations applied cleanly.")
    except asyncio.CancelledError:
        raise
    except Exception as err:
        logger.error("Database initialization or Alembic migration failed: %s", err)
        raise


async def get_db() -> AsyncGenerator:
    """
    Poskytuje SQLAlchemy AsyncSession.
    V produkci (ENV=production) je mock fallback zakázán — při nedostupné DB vyhodí DatabaseUnavailableError (RuntimeError / HTTP 503).
    """
    is_prod = _is_production()

    if engine is None or async_session_factory is None or isinstance(async_session_factory, _NullSessionFactory):
        if is_prod:
            raise DatabaseUnavailableError(
                "Database unavailable in production: SQLAlchemy engine is not initialized."
            )
        yield _MockSession()
        return

    session: Optional[AsyncSession] = None
    try:
        session = async_session_factory()
        await session.execute(text("SELECT 1"))
    except Exception as conn_err:
        if session is not None:
            try:
                await session.close()
            except Exception as close_err:
                logger.debug("Failed to close unavailable DB session: %s", close_err)
        if is_prod:
            logger.error("Database connection unavailable in production: %s", conn_err)
            raise DatabaseUnavailableError(
                f"Database connection unavailable in production: {conn_err}"
            ) from conn_err
        logger.warning("Database connection unavailable in non-prod, falling back to mock session: %s", conn_err)
        yield _MockSession()
        return

    try:
        yield session
    except Exception as e:
        from fastapi import HTTPException as _HTTPException

        await session.rollback()
        if not isinstance(e, _HTTPException):
            logger.error("Error during database session operation: %s", e)
        raise
    finally:
        await session.close()


async def get_audit_db() -> AsyncGenerator:
    """Poskytuje session s rolí omnis_audit_append (pokud je AUDIT_DATABASE_URL nastaveno), jinak primární DB."""
    if audit_engine is not None and audit_session_factory is not None:
        async with audit_session_factory() as session:
            try:
                yield session
            except Exception:
                await session.rollback()
                raise
            finally:
                await session.close()
        return
    async for session in get_db():
        yield session


async def set_pg_rls_context(db: AsyncSession, user_id: str, role: str = "STANDARD_USER") -> None:
    """Nastaví lokální PostgreSQL GUC proměnné pro RLS politiky v rámci aktuální transakce."""
    if db is None or isinstance(db, _MockSession):
        return
    bind = getattr(db, "bind", None)
    dialect_name = getattr(getattr(bind, "dialect", None), "name", "")
    if dialect_name != "postgresql":
        return
    await db.execute(text("SELECT set_config('omnis.current_user_id', :uid, true)"), {"uid": str(user_id)})
    await db.execute(text("SELECT set_config('omnis.current_role', :role, true)"), {"role": str(role)})


def get_pool_status() -> Dict[str, Any]:
    """Vrací diagnostiku stavu connection poolu pro /api/v1/health."""
    if engine is None:
        if _is_production():
            return {
                "driver": "unconfigured",
                "status": "unavailable",
                "pool_size": 0,
                "checked_in": 0,
                "checked_out": 0,
                "overflow": 0,
            }
        return {
            "driver": "mock",
            "status": "in_memory_emulation",
            "pool_size": 0,
            "checked_in": 0,
            "checked_out": 0,
            "overflow": 0,
        }

    try:
        pool = engine.pool
        return {
            "driver": "postgresql+asyncpg" if engine.dialect.name != "sqlite" else "sqlite+aiosqlite",
            "status": "connected",
            "pool_size": getattr(pool, "size", lambda: 20)(),
            "checked_in": getattr(pool, "checkedin", lambda: 0)(),
            "checked_out": getattr(pool, "checkedout", lambda: 0)(),
            "overflow": getattr(pool, "overflow", lambda: 0)(),
        }
    except Exception as e:
        return {
            "driver": "postgresql+asyncpg",
            "status": "error",
            "error": str(e),
        }


# ==========================================================
# Hybridní vyhledávání (64D HNSW Cosine Distance + RRF Fusion)
# ==========================================================

def project_embedding_to_64d(embedding: Optional[Iterable[float]]) -> List[float]:
    """Deterministicky promítne vstupní embedding vektor do L2-normalizovaného 64D vektoru."""
    if embedding is None:
        return [0.0] * 64
    raw = [float(v) if math.isfinite(float(v)) else 0.0 for v in embedding]
    if not raw:
        return [0.0] * 64

    buckets = [0.0] * 64
    counts = [0] * 64
    for idx, val in enumerate(raw):
        b = idx % 64
        buckets[b] += val
        counts[b] += 1

    averaged = [buckets[i] / counts[i] if counts[i] > 0 else 0.0 for i in range(64)]
    norm = math.sqrt(sum(v * v for v in averaged))
    if norm <= 1e-12:
        return [round(1.0 / math.sqrt(64.0), 6)] * 64
    return [round(v / norm, 6) for v in averaged]

async def upsert_rag_memory_64d(
    db: AsyncSession,
    *,
    user_id: str,
    content: str,
    embedding_64: List[float],
    domain: str = "SYSTEMS_INTELLIGENCE",
    thread_id: str = "thread_main",
    importance_score: float = 1.0,
    metadata_json: Optional[Dict[str, Any]] = None,
    idempotency_key: Optional[str] = None,
) -> bool:
    """
    Asynchronně a idempotentně uloží 64D vektor do tabulky rag_memory_64d.
    Vrací True při novém vložení, False při deduplikaci dle idempotency_key.
    """
    if db is None or isinstance(db, _MockSession):
        return False
    if len(embedding_64) != 64:
        raise ValueError(f"Expected 64D embedding vector, got {len(embedding_64)} dimensions.")

    import json
    import uuid as _uuid

    bind = getattr(db, "bind", None)
    dialect_name = getattr(getattr(bind, "dialect", None), "name", "")
    record_id = str(_uuid.uuid4())
    meta = metadata_json or {}

    if dialect_name == "postgresql":
        vec_literal = json.dumps([float(v) for v in embedding_64])
        sql = text("""
            INSERT INTO public.rag_memory_64d
                (id, user_id, thread_id, domain, content, embedding, importance_score, metadata_json, idempotency_key)
            VALUES
                (:id, :user_id, :thread_id, :domain, :content, CAST(:embedding AS vector(64)),
                 :importance_score, CAST(:metadata_json AS jsonb), :idempotency_key)
            ON CONFLICT (idempotency_key) DO NOTHING
            RETURNING id;
        """)
        res = await db.execute(
            sql,
            {
                "id": record_id,
                "user_id": user_id,
                "thread_id": thread_id,
                "domain": domain,
                "content": content,
                "embedding": vec_literal,
                "importance_score": float(importance_score),
                "metadata_json": json.dumps(meta),
                "idempotency_key": idempotency_key,
            },
        )
        return res.scalar_one_or_none() is not None

    from backend.models import RagMemory64D
    from sqlalchemy import select as sa_select

    if idempotency_key:
        existing = await db.execute(
            sa_select(RagMemory64D.id).where(RagMemory64D.idempotency_key == idempotency_key)
        )
        if existing.scalar_one_or_none() is not None:
            return False

    entry = RagMemory64D(
        id=record_id,
        user_id=user_id,
        thread_id=thread_id,
        domain=domain,
        content=content,
        embedding=[float(v) for v in embedding_64],
        importance_score=float(importance_score),
        metadata_json=meta,
        idempotency_key=idempotency_key,
    )
    db.add(entry)
    await db.flush()
    return True


async def hybrid_search_knowledge(
    query_text: str,
    query_embedding: Optional[List[float]] = None,
    limit: int = 5,
    rrf_k: int = 60,
    db: Optional[AsyncSession] = None,
    user_id: Optional[str] = None,
) -> List[Dict[str, Any]]:
    """
    Hybridní vyhledávání kombinující HNSW kosinovou vzdálenost (pgvector rag_memory_64d / vector_memories)
    a textové sparse vyhledávání pomocí Reciprocal Rank Fusion (RRF).
    Vzorec: RRF_score(d) = sum_{m in {dense, sparse}} (1 / (rrf_k + rank_m(d)))
    """
    results_map: Dict[str, Dict[str, Any]] = {}
    dense_ranks: Dict[str, int] = {}
    sparse_ranks: Dict[str, int] = {}

    if db is not None and not isinstance(db, _MockSession) and engine is not None:
        dialect_name = getattr(getattr(db, "bind", None), "dialect", None)
        dialect_str = getattr(dialect_name, "name", "") if dialect_name else engine.dialect.name
        try:
            # 1. HNSW kosinová vzdálenost (Dense retrieval) prioritně nad rag_memory_64d (PostgreSQL)
            if query_embedding and dialect_str != "sqlite":
                import json

                vec_64 = project_embedding_to_64d(query_embedding)
                query_vec_str = json.dumps(vec_64)
                try:
                    await db.execute(text("SET LOCAL hnsw.ef_search = 64;"))
                except Exception as tuning_err:
                    logger.debug("Optional hnsw.ef_search tuning skipped: %s", tuning_err)

                if user_id:
                    rag64_sql = text("""
                        SELECT id::text, content, domain, importance_score, metadata_json,
                               (embedding <=> CAST(:query_vec AS vector(64))) AS cosine_distance
                        FROM public.rag_memory_64d
                        WHERE user_id = :user_id
                        ORDER BY cosine_distance ASC
                        LIMIT :search_limit;
                    """)
                    rag_params = {"query_vec": query_vec_str, "user_id": user_id, "search_limit": limit * 2}
                else:
                    rag64_sql = text("""
                        SELECT id::text, content, domain, importance_score, metadata_json,
                               (embedding <=> CAST(:query_vec AS vector(64))) AS cosine_distance
                        FROM public.rag_memory_64d
                        ORDER BY cosine_distance ASC
                        LIMIT :search_limit;
                    """)
                    rag_params = {"query_vec": query_vec_str, "search_limit": limit * 2}

                try:
                    rag_res = await db.execute(rag64_sql, rag_params)
                    for rank, row in enumerate(rag_res.fetchall(), start=1):
                        doc_id = str(row[0])
                        dense_ranks[doc_id] = rank
                        if doc_id not in results_map:
                            results_map[doc_id] = {
                                "id": doc_id,
                                "content": row[1],
                                "memory_type": row[2] or "rag_64d",
                                "importance_score": float(row[3] or 1.0),
                                "metadata": row[4] or {},
                                "cosine_distance": float(row[5] or 0.0),
                            }
                except Exception as rag_err:
                    logger.debug("rag_memory_64d dense lookup fallback to vector_memories: %s", rag_err)

                if not dense_ranks:
                    if user_id:
                        dense_sql = text("""
                            SELECT vm.id, vm.content, vm.memory_type, vm.importance_score, vm.metadata_json,
                                   (vm.embedding_64 <=> CAST(:query_vec AS vector(64))) as cosine_distance
                            FROM vector_memories vm
                            JOIN conversations c ON vm.conversation_id = c.id
                            WHERE vm.embedding_64 IS NOT NULL AND c.user_id = :user_id
                            ORDER BY cosine_distance ASC
                            LIMIT :search_limit;
                        """)
                        dense_params = {"query_vec": query_vec_str, "user_id": user_id, "search_limit": limit * 2}
                    else:
                        dense_sql = text("""
                            SELECT id, content, memory_type, importance_score, metadata_json,
                                   (embedding_64 <=> CAST(:query_vec AS vector(64))) as cosine_distance
                            FROM vector_memories
                            WHERE embedding_64 IS NOT NULL
                            ORDER BY cosine_distance ASC
                            LIMIT :search_limit;
                        """)
                        dense_params = {"query_vec": query_vec_str, "search_limit": limit * 2}
                    dense_res = await db.execute(dense_sql, dense_params)
                    for rank, row in enumerate(dense_res.fetchall(), start=1):
                        doc_id = str(row[0])
                        dense_ranks[doc_id] = rank
                        if doc_id not in results_map:
                            results_map[doc_id] = {
                                "id": doc_id,
                                "content": row[1],
                                "memory_type": row[2],
                                "importance_score": float(row[3] or 1.0),
                                "metadata": row[4] or {},
                                "cosine_distance": float(row[5] or 0.0),
                            }

            # 2. Textové / Sparse vyhledávání nad rag_memory_64d (pokud existuje) a vector_memories
            try:
                if user_id:
                    if dialect_str == "sqlite":
                        sparse_rag_sql = text("""
                            SELECT id, content, domain, importance_score, metadata_json
                            FROM rag_memory_64d
                            WHERE user_id = :user_id AND content LIKE :pattern
                            ORDER BY importance_score DESC
                            LIMIT :search_limit;
                        """)
                    else:
                        sparse_rag_sql = text("""
                            SELECT id, content, domain, importance_score, metadata_json
                            FROM rag_memory_64d
                            WHERE user_id = :user_id AND content ILIKE :pattern
                            ORDER BY importance_score DESC
                            LIMIT :search_limit;
                        """)
                    sparse_rag_params = {"user_id": user_id, "pattern": f"%{query_text}%", "search_limit": limit * 2}
                else:
                    if dialect_str == "sqlite":
                        sparse_rag_sql = text("""
                            SELECT id, content, domain, importance_score, metadata_json
                            FROM rag_memory_64d
                            WHERE content LIKE :pattern
                            ORDER BY importance_score DESC
                            LIMIT :search_limit;
                        """)
                    else:
                        sparse_rag_sql = text("""
                            SELECT id, content, domain, importance_score, metadata_json
                            FROM rag_memory_64d
                            WHERE content ILIKE :pattern
                            ORDER BY importance_score DESC
                            LIMIT :search_limit;
                        """)
                    sparse_rag_params = {"pattern": f"%{query_text}%", "search_limit": limit * 2}
                sparse_rag_res = await db.execute(sparse_rag_sql, sparse_rag_params)
                for rank, row in enumerate(sparse_rag_res.fetchall(), start=1):
                    doc_id = str(row[0])
                    sparse_ranks[doc_id] = rank
                    if doc_id not in results_map:
                        results_map[doc_id] = {
                            "id": doc_id,
                            "content": row[1],
                            "memory_type": row[2] or "rag_64d",
                            "importance_score": float(row[3] or 1.0),
                            "metadata": row[4] or {},
                            "cosine_distance": 0.5,
                        }
            except Exception as sparse_err:
                logger.warning("Sparse rag_memory_64d search failed: %s", sparse_err)

            if user_id:
                if dialect_str == "sqlite":
                    sparse_sql = text("""
                        SELECT vm.id, vm.content, vm.memory_type, vm.importance_score, vm.metadata_json
                        FROM vector_memories vm
                        JOIN conversations c ON vm.conversation_id = c.id
                        WHERE c.user_id = :user_id AND vm.content LIKE :pattern
                        ORDER BY vm.importance_score DESC
                        LIMIT :search_limit;
                    """)
                else:
                    sparse_sql = text("""
                        SELECT vm.id, vm.content, vm.memory_type, vm.importance_score, vm.metadata_json
                        FROM vector_memories vm
                        JOIN conversations c ON vm.conversation_id = c.id
                        WHERE c.user_id = :user_id AND vm.content ILIKE :pattern
                        ORDER BY vm.importance_score DESC
                        LIMIT :search_limit;
                    """)
                sparse_params = {"user_id": user_id, "pattern": f"%{query_text}%", "search_limit": limit * 2}
            else:
                if dialect_str == "sqlite":
                    sparse_sql = text("""
                        SELECT id, content, memory_type, importance_score, metadata_json
                        FROM vector_memories
                        WHERE content LIKE :pattern
                        ORDER BY importance_score DESC
                        LIMIT :search_limit;
                    """)
                else:
                    sparse_sql = text("""
                        SELECT id, content, memory_type, importance_score, metadata_json
                        FROM vector_memories
                        WHERE content ILIKE :pattern
                        ORDER BY importance_score DESC
                        LIMIT :search_limit;
                    """)
                sparse_params = {"pattern": f"%{query_text}%", "search_limit": limit * 2}
            sparse_res = await db.execute(sparse_sql, sparse_params)
            for rank, row in enumerate(sparse_res.fetchall(), start=1):
                doc_id = str(row[0])
                if doc_id not in sparse_ranks:
                    sparse_ranks[doc_id] = len(sparse_ranks) + rank
                if doc_id not in results_map:
                    results_map[doc_id] = {
                        "id": doc_id,
                        "content": row[1],
                        "memory_type": row[2],
                        "importance_score": float(row[3] or 1.0),
                        "metadata": row[4] or {},
                        "cosine_distance": 0.5,
                    }
        except Exception as query_err:
            if _is_production():
                logger.error("CRITICAL: pgvector hybrid search failed in production: %s", query_err)
                raise DatabaseUnavailableError(f"Hybrid vector search failed in production: {query_err}") from query_err
            logger.warning("Chyba při pgvector hybridním dotazování: %s. Použije se záložní syntéza.", query_err)

    # 3. Fallback pokud databáze nevrátila výsledky (pouze mimo produkci; v produkci vrací prázdný seznam)
    if not results_map and not _is_production():
        fallback_docs = [
            {
                "id": f"mem-core-{i+1}",
                "content": f"O.M.N.I.S. AKGE-8D Invariant: {doc}",
                "memory_type": "epistemic_axiom",
                "importance_score": 0.95 - (i * 0.1),
                "metadata": {"domain": "SYSTEMS_INTELLIGENCE", "source": "bootstrap"},
                "cosine_distance": 0.05 * (i + 1),
            }
            for i, doc in enumerate([
                "Transdisciplinární invariance 8D tenzoru a nulová entropická tolerance.",
                "Deterministický HMAC-SHA256 auditní řetězec zaručuje nevratnost systémových rozhodnutí.",
                "Do-Calculus intervence P(Y|do(X=x)) odlišuje reálnou kauzalitu od korelací.",
            ])
        ]
        for rank, item in enumerate(fallback_docs, start=1):
            doc_id = item["id"]
            dense_ranks[doc_id] = rank
            sparse_ranks[doc_id] = rank
            results_map[doc_id] = item

    # 4. Aplikace Reciprocal Rank Fusion (RRF)
    scored_results = []
    for doc_id, doc in results_map.items():
        dense_rank = dense_ranks.get(doc_id, 1000)
        sparse_rank = sparse_ranks.get(doc_id, 1000)
        rrf_score = (1.0 / (rrf_k + dense_rank)) + (1.0 / (rrf_k + sparse_rank))
        doc["rrf_score"] = round(rrf_score, 6)
        scored_results.append(doc)

    scored_results.sort(key=lambda x: x["rrf_score"], reverse=True)
    return scored_results[:limit]
