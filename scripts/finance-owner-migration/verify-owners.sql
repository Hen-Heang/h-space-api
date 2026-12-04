-- Read-only check of Finance ownership around finance V3
-- (V3__finance_owner_app_users.sql). Run it BEFORE the migration and AFTER it,
-- save both outputs, and compare them:
--
--   psql "$DB_URL" -X -v ON_ERROR_STOP=1 -f verify-owners.sql > before.txt
--   (deploy / migrate)
--   psql "$DB_URL" -X -v ON_ERROR_STOP=1 -f verify-owners.sql > after.txt
--   diff before.txt after.txt
--
-- Expected differences, and only these:
--   * section 2: finance_owners_missing_from_app_users goes to 0
--     (in_app_users rises by the same number);
--   * section 4: the four <table>_user_id_fkey rows now reference app_users;
--   * section 5: a row for version 3.
-- Sections 1 and 3 (row counts, owner counts, checksums of every id/owner
-- pair, per-owner counts) must be identical. Any change there means a row was
-- lost or changed owner: stop and investigate.
--
-- Safety: the whole file runs in a READ ONLY transaction that is rolled back,
-- so it cannot write even by mistake. It reads ids and owner UUIDs only, never
-- amounts, descriptions or notes. Use it only against a database you are
-- allowed to read - for this change that means a local or sandbox database.
-- It is never to be pointed at Neon luyra or any real Finance data.
--
-- Searches the session's search_path, so set it first if the tables live in
-- another schema (SET search_path TO hub_api_test).
--
-- Tested by hub-api FinanceOwnerMigrationIntegrationTest. The test splits
-- this file on semicolons, so keep them out of the comments.

BEGIN TRANSACTION READ ONLY;

-- 1. Per table: rows, distinct owners, and a checksum of every (id, owner)
--    pair in id order. Same checksum = same rows with the same owners.
SELECT table_name, row_count, owner_count, id_owner_checksum
FROM (
    SELECT 'finance_categories' AS table_name, count(*) AS row_count,
           count(DISTINCT user_id) AS owner_count,
           md5(coalesce(string_agg(id::text || ':' || user_id::text, ',' ORDER BY id), ''))
               AS id_owner_checksum
    FROM finance_categories
    UNION ALL
    SELECT 'finance_payment_methods', count(*), count(DISTINCT user_id),
           md5(coalesce(string_agg(id::text || ':' || user_id::text, ',' ORDER BY id), ''))
    FROM finance_payment_methods
    UNION ALL
    SELECT 'finance_recurring_transactions', count(*), count(DISTINCT user_id),
           md5(coalesce(string_agg(id::text || ':' || user_id::text, ',' ORDER BY id), ''))
    FROM finance_recurring_transactions
    UNION ALL
    SELECT 'finance_transactions', count(*), count(DISTINCT user_id),
           md5(coalesce(string_agg(id::text || ':' || user_id::text, ',' ORDER BY id), ''))
    FROM finance_transactions
) t
ORDER BY table_name;

-- 2. Finance owners across all four tables, and where each one is anchored.
WITH owners AS (
    SELECT user_id FROM finance_categories
    UNION
    SELECT user_id FROM finance_payment_methods
    UNION
    SELECT user_id FROM finance_recurring_transactions
    UNION
    SELECT user_id FROM finance_transactions
)
SELECT count(*) AS finance_owners,
       count(*) FILTER (WHERE EXISTS (SELECT 1 FROM users u WHERE u.id = o.user_id))
           AS in_users,
       count(*) FILTER (WHERE EXISTS (SELECT 1 FROM app_users a WHERE a.id = o.user_id))
           AS in_app_users,
       count(*) FILTER (WHERE NOT EXISTS (SELECT 1 FROM app_users a WHERE a.id = o.user_id))
           AS finance_owners_missing_from_app_users
FROM owners o;

-- 3. Per owner: how many rows they own in each table.
WITH owners AS (
    SELECT user_id FROM finance_categories
    UNION
    SELECT user_id FROM finance_payment_methods
    UNION
    SELECT user_id FROM finance_recurring_transactions
    UNION
    SELECT user_id FROM finance_transactions
)
SELECT o.user_id::text AS user_id,
       (SELECT count(*) FROM finance_categories c WHERE c.user_id = o.user_id) AS categories,
       (SELECT count(*) FROM finance_payment_methods p WHERE p.user_id = o.user_id)
           AS payment_methods,
       (SELECT count(*) FROM finance_recurring_transactions r WHERE r.user_id = o.user_id)
           AS recurring_rules,
       (SELECT count(*) FROM finance_transactions x WHERE x.user_id = o.user_id)
           AS transactions
FROM owners o
ORDER BY o.user_id;

-- 4. Every foreign key on the four tables: what it references and its full
--    definition (columns, target, ON DELETE). The composite keys must not change.
SELECT c.conrelid::regclass::text AS table_name,
       c.conname                  AS constraint_name,
       c.confrelid::regclass::text AS references_table,
       pg_get_constraintdef(c.oid) AS definition
FROM pg_constraint c
WHERE c.contype = 'f'
  AND c.conrelid IN ('finance_categories'::regclass, 'finance_payment_methods'::regclass,
                     'finance_recurring_transactions'::regclass,
                     'finance_transactions'::regclass)
ORDER BY 1, 2;

-- 5. Finance migration history.
SELECT version, description, success
FROM flyway_finance_schema_history
WHERE version IS NOT NULL
ORDER BY installed_rank;

ROLLBACK;
