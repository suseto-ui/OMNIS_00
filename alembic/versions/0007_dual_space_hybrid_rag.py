"""Add dual-space hybrid RAG columns: embedding_v2 halfvec(768), content_tsv GIN with unaccent, and age_node_code link to omnis_causal_graph while preserving 64D offline parity.

Revision ID: 0007_dual_space_hybrid_rag
Revises: 0006_rate_limit_and_breaker
Create Date: 2026-12-24 12:00:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa

revision: str = "0007_dual_space_hybrid_rag"
down_revision: Union[str, Sequence[str], None] = "0006_rate_limit_and_breaker"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

_TARGET_TABLES = ("vector_memories", "rag_memory_64d")


def upgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    if dialect_name == "postgresql":
        op.execute("CREATE EXTENSION IF NOT EXISTS unaccent;")
        op.execute("CREATE EXTENSION IF NOT EXISTS vector;")
        op.execute(
            """
            CREATE OR REPLACE FUNCTION public.omnis_unaccent_simple(input_text text)
            RETURNS text
            LANGUAGE sql
            IMMUTABLE
            STRICT
            PARALLEL SAFE
            SET search_path = pg_catalog, public
            AS $$
                SELECT lower(public.unaccent('public.unaccent'::regdictionary, COALESCE(input_text, '')));
            $$;
            """
        )

    for table_name in _TARGET_TABLES:
        if table_name not in existing_tables:
            continue
        existing_cols = {c["name"] for c in inspector.get_columns(table_name)}

        if dialect_name == "postgresql":
            # Dual-space: zachovat existující 64D sloupec (embedding_64 / embedding) pro offline Android TF-IDF paritu!
            if "embedding_v2" not in existing_cols:
                op.execute(
                    f"ALTER TABLE public.{table_name} ADD COLUMN IF NOT EXISTS embedding_v2 halfvec(768);"
                )
            if "content_tsv" not in existing_cols:
                op.execute(
                    f"ALTER TABLE public.{table_name} ADD COLUMN IF NOT EXISTS content_tsv tsvector;"
                )
            if "age_node_code" not in existing_cols:
                op.execute(
                    f"ALTER TABLE public.{table_name} ADD COLUMN IF NOT EXISTS age_node_code VARCHAR(32);"
                )

            # Backfill tsvector a trigger pro průběžnou aktualizaci bez ztráty stávajících dat
            op.execute(
                f"""
                UPDATE public.{table_name}
                SET content_tsv = to_tsvector('simple', public.omnis_unaccent_simple(COALESCE(content, '')))
                WHERE content_tsv IS NULL;
                """
            )
            op.execute(
                f"""
                CREATE OR REPLACE FUNCTION public.trg_fn_{table_name}_update_tsv()
                RETURNS trigger
                LANGUAGE plpgsql
                AS $$
                BEGIN
                    NEW.content_tsv := to_tsvector('simple', public.omnis_unaccent_simple(COALESCE(NEW.content, '')));
                    RETURN NEW;
                END;
                $$;
                """
            )
            op.execute(
                f"""
                DROP TRIGGER IF EXISTS trg_{table_name}_update_tsv ON public.{table_name};
                CREATE TRIGGER trg_{table_name}_update_tsv
                BEFORE INSERT OR UPDATE OF content ON public.{table_name}
                FOR EACH ROW
                EXECUTE FUNCTION public.trg_fn_{table_name}_update_tsv();
                """
            )
            # HNSW index nad halfvec(768) + GIN index nad content_tsv + B-tree nad age_node_code (Apache AGE vazba)
            # POZOR (provozní lock): `CREATE INDEX` uvnitř Alembic transakce drží `SHARE` lock (blokuje souběžné zápisy).
            # Na velkých produkčních tabulkách spusťte předem `CREATE INDEX CONCURRENTLY` mimo transakční blok
            # a poté ověřte `pg_index.indisvalid = true` přes `scripts/verify_hnsw_explain.py --print-validity-sql`.
            op.execute(
                f"""
                CREATE INDEX IF NOT EXISTS ix_{table_name}_hnsw_v2
                ON public.{table_name}
                USING hnsw (embedding_v2 halfvec_cosine_ops)
                WITH (m = 16, ef_construction = 64);
                """
            )
            op.execute(
                f"""
                CREATE INDEX IF NOT EXISTS ix_{table_name}_content_tsv_gin
                ON public.{table_name}
                USING gin (content_tsv);
                """
            )
            op.execute(
                f"""
                CREATE INDEX IF NOT EXISTS ix_{table_name}_age_node_code
                ON public.{table_name} (age_node_code);
                """
            )
        else:
            if "embedding_v2" not in existing_cols:
                op.add_column(table_name, sa.Column("embedding_v2", sa.JSON(), nullable=True))
            if "content_tsv" not in existing_cols:
                op.add_column(table_name, sa.Column("content_tsv", sa.Text(), nullable=True))
            if "age_node_code" not in existing_cols:
                op.add_column(table_name, sa.Column("age_node_code", sa.String(length=32), nullable=True))


def downgrade() -> None:
    # VAROVÁNÍ: Destruktivní operace — odstraní sloupce `embedding_v2`, `content_tsv` a `age_node_code`
    # včetně veškerých uložených 768D embeddingů. Před spuštěním v produkci ověřte zálohu PG17.
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    for table_name in reversed(_TARGET_TABLES):
        if table_name not in existing_tables:
            continue
        existing_cols = {c["name"] for c in inspector.get_columns(table_name)}
        if dialect_name == "postgresql":
            op.execute(f"DROP TRIGGER IF EXISTS trg_{table_name}_update_tsv ON public.{table_name};")
            op.execute(f"DROP FUNCTION IF EXISTS public.trg_fn_{table_name}_update_tsv();")
            op.execute(f"DROP INDEX IF EXISTS public.ix_{table_name}_age_node_code;")
            op.execute(f"DROP INDEX IF EXISTS public.ix_{table_name}_content_tsv_gin;")
            op.execute(f"DROP INDEX IF EXISTS public.ix_{table_name}_hnsw_v2;")
            for col_name in ("age_node_code", "content_tsv", "embedding_v2"):
                if col_name in existing_cols:
                    op.execute(f"ALTER TABLE public.{table_name} DROP COLUMN IF EXISTS {col_name};")
        else:
            for col_name in ("age_node_code", "content_tsv", "embedding_v2"):
                if col_name in existing_cols:
                    op.drop_column(table_name, col_name)

    if dialect_name == "postgresql":
        op.execute("DROP FUNCTION IF EXISTS public.omnis_unaccent_simple(text);")
