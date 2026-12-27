-- Read-only role for NL2SQL (matches app.adventureworks.username / password).
-- Idempotent: safe to re-run from start.ps1 after every boot.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'mda_read') THEN
        CREATE ROLE mda_read LOGIN PASSWORD 'mda_read' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
    END IF;
END
$$;

-- Re-assert restrictive role attributes on every boot so a manual or accidental
-- escalation (SUPERUSER / CREATEDB / CREATEROLE / REPLICATION) cannot persist.
ALTER ROLE mda_read NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;

-- Defense-in-depth: revoke every privilege (PostgreSQL REVOKE is a no-op warning
-- when nothing was granted, so this is safe to run repeatedly), then regrant the
-- read-only set below.
REVOKE ALL ON SCHEMA "HumanResources", "Person", "Production", "Purchasing", "Sales", public FROM mda_read;
REVOKE ALL ON ALL TABLES IN SCHEMA "HumanResources", "Person", "Production", "Purchasing", "Sales", public FROM mda_read;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA "HumanResources", "Person", "Production", "Purchasing", "Sales", public FROM mda_read;

GRANT CONNECT ON DATABASE postgres TO mda_read;
GRANT USAGE ON SCHEMA "HumanResources", "Person", "Production", "Purchasing", "Sales", public TO mda_read;
GRANT SELECT ON ALL TABLES IN SCHEMA "HumanResources", "Person", "Production", "Purchasing", "Sales", public TO mda_read;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA "HumanResources", "Person", "Production", "Purchasing", "Sales", public TO mda_read;

ALTER DEFAULT PRIVILEGES IN SCHEMA "HumanResources" GRANT SELECT ON TABLES TO mda_read;
ALTER DEFAULT PRIVILEGES IN SCHEMA "Person" GRANT SELECT ON TABLES TO mda_read;
ALTER DEFAULT PRIVILEGES IN SCHEMA "Production" GRANT SELECT ON TABLES TO mda_read;
ALTER DEFAULT PRIVILEGES IN SCHEMA "Purchasing" GRANT SELECT ON TABLES TO mda_read;
ALTER DEFAULT PRIVILEGES IN SCHEMA "Sales" GRANT SELECT ON TABLES TO mda_read;
