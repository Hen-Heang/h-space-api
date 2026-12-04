# Finance owner migration (finance V3, SEC-06 Phase B)

Migration: `hub-api/src/main/resources/db/finance-migration/V3__finance_owner_app_users.sql`.
Design and status: [`docs/finance-api.md` § Ownership identity](../../docs/finance-api.md#ownership-identity-sec-06-phase-b).

| File | What it does |
|---|---|
| `verify-owners.sql` | Read-only before/after check: rows, owners, checksums, foreign keys, history |

Use synthetic or sandbox data only. Never point these at Neon `luyra`, real
Finance data or production without the owner's explicit approval.

## Before / after check

```sh
psql "$DB_URL" -X -v ON_ERROR_STOP=1 -f verify-owners.sql > before.txt
# deploy hub-api; Flyway applies finance V3 at start-up
psql "$DB_URL" -X -v ON_ERROR_STOP=1 -f verify-owners.sql > after.txt
diff before.txt after.txt
```

The script's header lists the only differences you should see. Sections 1
and 3 must be identical.

## The SQL, step by step

**`LOCK TABLE … IN SHARE ROW EXCLUSIVE MODE`.** Takes a lock that lets other
sessions keep reading but blocks their `INSERT`, `UPDATE` and `DELETE` until
this transaction ends. It stops another instance from writing a finance row
for a brand-new owner between the backfill and the new foreign key.

**`DO $$ … $$` precondition block.** An anonymous PL/pgSQL block. For each
table it counts rows whose `user_id` has no `users` row. It also reads
`pg_constraint` to check that `<table>_user_id_fkey` exists and references
`users`. Either problem triggers `RAISE EXCEPTION`, which aborts the
migration. Nothing gets repaired or deleted automatically.

**`INSERT INTO … SELECT` with `UNION`.** `INSERT INTO app_users (id) SELECT …`
inserts the rows a query returns instead of literal values.

- `UNION`, unlike `UNION ALL`, removes duplicates. An owner with rows in all
  four tables therefore appears once, which is the same effect as `SELECT
  DISTINCT` over the combined set.
- The Inbox migration used `SELECT DISTINCT user_id FROM inbox_items` because
  it read one table. With four tables, `UNION` does the de-duplication.

**`ON CONFLICT (id) DO NOTHING`.** When an inserted `id` already exists (for
example, the owner already has an Inbox row), PostgreSQL skips that row
instead of failing. The existing row, including its `created_at`, is left
untouched. That makes the backfill safe to overlap with existing data, and
the services' `ensure()` safe to call again and again or from two requests
at once. It is the same statement, one id at a time.

**`ALTER TABLE … DROP CONSTRAINT`.** Removes the old `user_id → users(id)` key.
There is deliberately no `IF EXISTS`: a missing or differently named
constraint must fail, not be skipped. Skipping it would leave the old key in
place next to the new one.

**`ALTER TABLE … ADD CONSTRAINT … FOREIGN KEY (user_id) REFERENCES app_users (id) ON DELETE CASCADE`.**
Adds the new key under the same name.

- Without `NOT VALID`, PostgreSQL validates every existing row before the key
  is accepted. If any `user_id` were missing from `app_users`, the statement
  would fail, and so would the migration.
- That is foreign-key validation: proof that the existing data already obeys
  the new rule, not only rows written later.
- `ON DELETE CASCADE` keeps the old behaviour, now starting from `app_users`.

**Transaction rollback.** PostgreSQL DDL is transactional, and Flyway runs
each migration file in one transaction. If any statement fails, every
earlier statement in the file is undone: the lock, the backfill, and the keys
already re-pointed. The database stays exactly at finance V2, and Flyway
records no successful version 3. `FinanceOwnerMigrationIntegrationTest`
forces a failure after the backfill and three of the four keys to prove
this. In the services, `ensure()` runs inside the create's `@Transactional`,
so a create refused later in the same call rolls back its `app_users` row
too.

## Rollback strategy

1. **V3 fails while starting up.** Nothing to undo: the migration rolled
   itself back, and hub-api fails to start. Railway keeps the previous
   deployment serving. Read the `finance V3:` error, fix the data or the
   constraint by hand with owner approval, and redeploy. Don't edit V3 once
   it has run anywhere.
2. **V3 succeeded, the code needs to go back.** Prefer a forward fix.
   - Before Phase B, the code doesn't call `ensure()`. Under that old image
     with the V3 schema, a member's first-ever Finance create would 409 until
     they have an `app_users` row.
   - Existing owners are unaffected, because V3 anchored them all.
   - If you must roll back the image anyway, accept that limitation or
     pre-anchor known users with the same `INSERT … ON CONFLICT DO NOTHING`.
3. **The schema itself must go back to `users`.** This is a new forward
   migration (`V4__…`), never an edit of V3 or of Flyway's history, and it
   needs the owner's approval.
   - It must first prove that every finance owner has a `users` row, with the
     same `RAISE EXCEPTION` guard as V3's step 2.
   - Supabase-only members who wrote Finance after V3 have no `users` row.
     Such a revert must stop on them, never delete their data.
   - Shape: lock the four tables, run the guard, then
     `DROP CONSTRAINT <table>_user_id_fkey` and re-add it against
     `users (id) ON DELETE CASCADE`. The `app_users` rows can stay, because
     the Inbox still uses them.
4. **Before any non-local run**, take a restorable copy (a Neon branch, or
   `pg_dump` of the target database) and save `before.txt` from the check
   above.
