#!/usr/bin/env bash
set -euo pipefail

# Applies PostgreSQL role passwords securely via psql \getenv (never leaked on argv)
# and enforces idempotent least-privilege ownership & ElectricSQL / ZK Ledger hardening.
psql_exec() {
  psql -v ON_ERROR_STOP=1 --username "${POSTGRES_USER:-postgres}" --dbname "${POSTGRES_DB:-omnis_db}" "$@"
}

if [[ -n "${POSTGRES_APP_PASSWORD:-}" ]]; then
  psql_exec <<'SQL'
\getenv pw POSTGRES_APP_PASSWORD
ALTER ROLE omnis_app_rw WITH PASSWORD :'pw';
SQL
fi

if [[ -n "${POSTGRES_AUDIT_PASSWORD:-}" ]]; then
  psql_exec <<'SQL'
\getenv pw POSTGRES_AUDIT_PASSWORD
ALTER ROLE omnis_audit_append WITH PASSWORD :'pw';
SQL
fi

if [[ -n "${POSTGRES_SYNC_PASSWORD:-}" ]]; then
  psql_exec <<'SQL'
\getenv pw POSTGRES_SYNC_PASSWORD
ALTER ROLE omnis_sync_repl WITH PASSWORD :'pw';
SQL
fi

psql_exec -v db_name="${POSTGRES_DB:-omnis_db}" <<'SQL'
-- 1. Role capabilities & schema boundaries
ALTER ROLE omnis_sync_repl WITH REPLICATION;
GRANT CREATE ON DATABASE :"db_name" TO omnis_sync_repl;

GRANT USAGE, CREATE ON SCHEMA public TO omnis_app_rw;
REVOKE CREATE ON SCHEMA public FROM omnis_sync_repl;
GRANT USAGE ON SCHEMA public TO omnis_sync_repl;
GRANT USAGE ON SCHEMA public TO omnis_audit_append;

-- 2. ElectricSQL publication ownership & strict 4-table replication scope
DO $$
DECLARE
    tbl TEXT;
    extra_rec RECORD;
    synced_tables TEXT[] := ARRAY['messages', 'goals', 'rag_fragments', 'tensor_states_8d'];
BEGIN
    FOREACH tbl IN ARRAY synced_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('ALTER TABLE public.%I REPLICA IDENTITY FULL', tbl);
        END IF;
    END LOOP;

    IF NOT EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'electric_publication_default') THEN
        CREATE PUBLICATION electric_publication_default;
    END IF;

    FOR extra_rec IN
        SELECT schemaname, tablename
          FROM pg_publication_tables
         WHERE pubname = 'electric_publication_default'
           AND NOT (schemaname = 'public' AND tablename = ANY(synced_tables))
    LOOP
        EXECUTE format('ALTER PUBLICATION electric_publication_default DROP TABLE %I.%I', extra_rec.schemaname, extra_rec.tablename);
    END LOOP;

    FOREACH tbl IN ARRAY synced_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL
           AND NOT EXISTS (
               SELECT 1
                 FROM pg_publication_tables
                WHERE pubname = 'electric_publication_default'
                  AND schemaname = 'public'
                  AND tablename = tbl
           ) THEN
            EXECUTE format('ALTER PUBLICATION electric_publication_default ADD TABLE public.%I', tbl);
        END IF;
    END LOOP;

    ALTER PUBLICATION electric_publication_default OWNER TO omnis_sync_repl;
END
$$;

-- Revoke all blanket table/sequence grants from omnis_sync_repl, then allow SELECT only on the 4 synced tables
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM omnis_sync_repl;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM omnis_sync_repl;
DO $$
DECLARE
    tbl TEXT;
    synced_tables TEXT[] := ARRAY['messages', 'goals', 'rag_fragments', 'tensor_states_8d'];
BEGIN
    FOREACH tbl IN ARRAY synced_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT ON TABLE public.%I TO omnis_sync_repl', tbl);
        END IF;
    END LOOP;
END
$$;

-- 3. Hardening public.zk_audit_ledger: postgres ownership + strict append-only ACLs (never UPDATE/DELETE/TRUNCATE)
DO $$
DECLARE
    v_seq TEXT;
BEGIN
    IF to_regclass('public.zk_audit_ledger') IS NOT NULL THEN
        ALTER TABLE public.zk_audit_ledger OWNER TO postgres;

        v_seq := pg_get_serial_sequence('public.zk_audit_ledger', 'seq_id');
        IF v_seq IS NOT NULL THEN
            EXECUTE format('ALTER SEQUENCE %s OWNER TO postgres', v_seq);
            EXECUTE format('REVOKE ALL ON SEQUENCE %s FROM PUBLIC, omnis_app_rw, omnis_audit_append, omnis_sync_repl', v_seq);
            EXECUTE format('GRANT USAGE, SELECT ON SEQUENCE %s TO omnis_audit_append, omnis_app_rw', v_seq);
        END IF;

        IF to_regprocedure('public.zk_audit_ledger_before_insert()') IS NOT NULL THEN
            ALTER FUNCTION public.zk_audit_ledger_before_insert() OWNER TO postgres;
        END IF;
        IF to_regprocedure('public.zk_audit_ledger_forbid_mutation()') IS NOT NULL THEN
            ALTER FUNCTION public.zk_audit_ledger_forbid_mutation() OWNER TO postgres;
        END IF;

        REVOKE ALL ON TABLE public.zk_audit_ledger FROM PUBLIC, omnis_app_rw, omnis_audit_append, omnis_sync_repl;
        GRANT SELECT, INSERT ON TABLE public.zk_audit_ledger TO omnis_audit_append;
        GRANT SELECT, INSERT ON TABLE public.zk_audit_ledger TO omnis_app_rw;
    END IF;
END
$$;

-- 4. Narrow default privileges: never auto-grant future tables/sequences to omnis_sync_repl
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public REVOKE ALL ON TABLES FROM omnis_sync_repl;
ALTER DEFAULT PRIVILEGES FOR ROLE omnis_app_rw IN SCHEMA public REVOKE ALL ON TABLES FROM omnis_sync_repl;
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public REVOKE ALL ON SEQUENCES FROM omnis_sync_repl;
ALTER DEFAULT PRIVILEGES FOR ROLE omnis_app_rw IN SCHEMA public REVOKE ALL ON SEQUENCES FROM omnis_sync_repl;

ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public REVOKE ALL ON TABLES FROM omnis_app_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO omnis_app_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO omnis_app_rw;

-- 5. Apache AGE & Server Vault runtime grants for omnis_app_rw
DO $$
DECLARE
    v_graph_nsp TEXT;
    tbl TEXT;
    vault_tables TEXT[] := ARRAY['secret_vault', 'runtime_config', 'model_registry', 'prompt_policies'];
BEGIN
    IF EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'ag_catalog') THEN
        GRANT USAGE ON SCHEMA ag_catalog TO omnis_app_rw;
        IF to_regclass('ag_catalog.ag_graph') IS NOT NULL THEN
            GRANT SELECT ON ag_catalog.ag_graph, ag_catalog.ag_label TO omnis_app_rw;
        END IF;
        GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA ag_catalog TO omnis_app_rw;

        SELECT n.nspname
          INTO v_graph_nsp
          FROM ag_catalog.ag_graph g
          JOIN pg_namespace n ON n.oid = g.namespace
         WHERE g.name = 'omnis_causal_graph';

        IF v_graph_nsp IS NOT NULL THEN
            EXECUTE format('GRANT USAGE ON SCHEMA %I TO omnis_app_rw', v_graph_nsp);
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO omnis_app_rw', v_graph_nsp);
            EXECUTE format('GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA %I TO omnis_app_rw', v_graph_nsp);
        END IF;
    END IF;

    FOREACH tbl IN ARRAY vault_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON public.%I TO omnis_app_rw', tbl);
        END IF;
    END LOOP;
END
$$;
SQL
