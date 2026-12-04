-- SEC-06 Phase B: Finance ownership moves from security-api's users table to
-- hub's app_users anchor (db/hub-migration/V3__app_users.sql, decision H4).
--
-- Why: the four finance tables' user_id referenced users(id), so only an
-- account with a Spring password row could own Finance data, and a
-- Supabase-only member's first write broke the foreign key (409). Under Auth
-- V2 the product identity is the Supabase user id; app_users records that id
-- and nothing else (no email, password, role or profile). The services now
-- call AppUserRepository.ensure(userId) before their first write, as the
-- Inbox does.
--
-- Ordering: HubFlywayConfig runs hub's migrations before finance's, so
-- app_users always exists by the time this runs.
--
-- What changes, and nothing else:
--   * every distinct finance owner gets an app_users row (same UUID);
--   * the four user_id foreign keys point at app_users(id), still
--     ON DELETE CASCADE.
-- What stays exactly as it was: every finance row and its user_id, the
-- composite foreign keys (x_id, user_id), the UNIQUE (id, user_id)
-- constraints, the (user_id, lower(name)) unique indexes, every other index
-- and check. No table is dropped, truncated or rewritten.
--
-- ON DELETE CASCADE, kept deliberately (the same choice as inbox_items):
--   * deleting an app_users row deletes that owner's finance rows, all four
--     tables, in one statement. The composite foreign keys between them are
--     NO ACTION, checked at the end of that statement, by which time every
--     row of that owner is gone, so the cascade can't be blocked halfway;
--   * deleting a legacy users row no longer touches finance. Accounts are
--     soft-deleted (users.deleted_at) in the application, so this only
--     changes a hard DELETE run by hand. Account deletion is out of Auth V2's
--     scope (docs/auth-v2.md); removing a member's Finance means deleting
--     their app_users row, which also removes their Inbox.
--
-- Failure safety: PostgreSQL runs this whole file in one transaction (Flyway
-- default), so any error below rolls back everything - the backfill too - and
-- the old users(id) foreign keys stay in place. Nothing here deletes a row.

-- 1. Stop concurrent finance writes until commit (reads still work). Without
--    it, a row written between the backfill and the new foreign key by an
--    instance still on the old code could have an owner with no app_users row.
LOCK TABLE finance_categories, finance_payment_methods,
    finance_recurring_transactions, finance_transactions
    IN SHARE ROW EXCLUSIVE MODE;

-- 2. Preconditions. Stop, never repair: an import or a hand edit that left
--    the schema in an unexpected state must be looked at by a person.
DO $$
DECLARE
    t        TEXT;
    orphans  BIGINT;
    target   REGCLASS;
BEGIN
    FOREACH t IN ARRAY ARRAY['finance_categories', 'finance_payment_methods',
                             'finance_recurring_transactions', 'finance_transactions']
    LOOP
        -- Every owner must be a real account today. With the old foreign key
        -- in place this is always zero; it catches a key someone removed.
        EXECUTE format(
            'SELECT count(*) FROM %I f WHERE NOT EXISTS'
            ' (SELECT 1 FROM users u WHERE u.id = f.user_id)', t)
            INTO orphans;
        IF orphans > 0 THEN
            RAISE EXCEPTION
                'finance V3: % has % row(s) whose user_id is not in users; fix them before migrating',
                t, orphans;
        END IF;

        -- The constraint about to be replaced must be the one V1/V2 created,
        -- pointing at users. A different name or target means drift.
        SELECT c.confrelid::regclass INTO target
        FROM pg_constraint c
        WHERE c.conrelid = t::regclass
          AND c.conname = t || '_user_id_fkey'
          AND c.contype = 'f';
        IF target IS NULL OR target <> 'users'::regclass THEN
            RAISE EXCEPTION
                'finance V3: expected %_user_id_fkey referencing users, found %',
                t, coalesce(target::text, 'none');
        END IF;
    END LOOP;
END $$;

-- 3. Backfill: one app_users row per distinct finance owner. UNION removes
--    duplicates across the four tables; ON CONFLICT keeps owners who already
--    have a row (from the Inbox) untouched, so this is safe to overlap.
INSERT INTO app_users (id)
SELECT user_id FROM finance_categories
UNION
SELECT user_id FROM finance_payment_methods
UNION
SELECT user_id FROM finance_recurring_transactions
UNION
SELECT user_id FROM finance_transactions
ON CONFLICT (id) DO NOTHING;

-- 4. Re-point the four foreign keys. No IF EXISTS: step 2 proved each one
--    exists. ADD CONSTRAINT validates every existing row (no NOT VALID), so a
--    row without an app_users owner fails the migration here instead of
--    being accepted or removed.
ALTER TABLE finance_categories DROP CONSTRAINT finance_categories_user_id_fkey;
ALTER TABLE finance_categories
    ADD CONSTRAINT finance_categories_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES app_users (id) ON DELETE CASCADE;

ALTER TABLE finance_payment_methods DROP CONSTRAINT finance_payment_methods_user_id_fkey;
ALTER TABLE finance_payment_methods
    ADD CONSTRAINT finance_payment_methods_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES app_users (id) ON DELETE CASCADE;

ALTER TABLE finance_recurring_transactions
    DROP CONSTRAINT finance_recurring_transactions_user_id_fkey;
ALTER TABLE finance_recurring_transactions
    ADD CONSTRAINT finance_recurring_transactions_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES app_users (id) ON DELETE CASCADE;

ALTER TABLE finance_transactions DROP CONSTRAINT finance_transactions_user_id_fkey;
ALTER TABLE finance_transactions
    ADD CONSTRAINT finance_transactions_user_id_fkey
        FOREIGN KEY (user_id) REFERENCES app_users (id) ON DELETE CASCADE;
