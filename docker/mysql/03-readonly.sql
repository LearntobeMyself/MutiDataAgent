-- Read-only role for NL2SQL (Chinook MySQL). Idempotent: safe on the first
-- docker-entrypoint-initdb.d run and on every subsequent boot from
-- scripts/ensure-db-readonly.ps1.
CREATE USER IF NOT EXISTS 'mda_read'@'%' IDENTIFIED BY 'change_me';

-- Prime the account with a grant so the REVOKE below can never fail with
-- "there is no such grant" on a freshly created (zero-privilege) account.
GRANT SELECT ON chinook.* TO 'mda_read'@'%';

-- Defense-in-depth: drop every privilege except SELECT (this also clears any
-- manual WITH GRANT OPTION escalation), then regrant the only thing NL2SQL uses.
REVOKE GRANT OPTION ON chinook.* FROM 'mda_read'@'%';
REVOKE ALL PRIVILEGES ON chinook.* FROM 'mda_read'@'%';
GRANT SELECT ON chinook.* TO 'mda_read'@'%';

FLUSH PRIVILEGES;
