# Finance (in hub-api)

Personal finance area of H-Space. It is where the Luyra finance
backend is moving. Since 2026-11-26 it lives inside `hub-api`, the one
deployed app (package `com.henheang.financeapi`, migrations
`hub-api/src/main/resources/db/finance-migration/`, history table
`flyway_finance_schema_history`); before that it was a separate
`finance-api` module on port 8083. It is secured by `security-api`'s JWTs
like the hub area — unless both `HUB_SUPABASE_AUTH_ENABLED` and
`HUB_SUPABASE_FINANCE_ENABLED` are on, when it takes Supabase access tokens
only, with admission and "aal2 if enrolled" (SEC-06 Phase A, sandbox only;
see [Auth V2 § Finance](auth-v2.md#finance-on-the-pilot-chain-sec-06-phase-a)).
The controllers take the caller from `HubCurrentUser` either way. Swagger
group: `finance` (`/api/finance/**`). The
planning docs in `docs/finance/` still say `finance-api` — read that as
this area of `hub-api`.

## Current state

**Phases 1a, 1b and 2 are merged to `main`** (#27 lookups, #31
transactions, bulk and suggestions). They cover API-CONTRACT #1–8 and #10–15:

| Path | Methods |
|---|---|
| `/api/finance/categories` | `GET`, `POST` |
| `/api/finance/categories/{id}` | `PATCH`, `DELETE` |
| `/api/finance/payment-methods` | `GET`, `POST` |
| `/api/finance/payment-methods/{id}` | `PATCH`, `DELETE` |
| `/api/finance/transactions` | `GET` (filters, sort, 20 per page), `POST` |
| `/api/finance/transactions/{id}` | `PATCH` (full replace, like Luyra), `DELETE` |
| `/api/finance/transactions/bulk` | `POST`: delete or recategorize up to 200, in one transaction |
| `/api/finance/transactions/suggestions` | `GET`: description autocomplete, last 365 Seoul days, max 6 |
| `/api/finance/analytics/categories` | `GET ?month=YYYY-MM` (required): the month's expenses summed per category, largest first, plus one `Uncategorized` entry (`categoryId: null`); `{month, totalExpenseKrw, categories: CategoryAmount[]}`. Read-only, `NamedParameterJdbcTemplate` (`FinanceReportRepository`). A Spring-only path: Luyra returns the same entries inside `overview.categories` |

How it works:

- **Migrations.** Its own Flyway history: `db/finance-migration`, table
  `flyway_finance_schema_history`. `HubFlywayConfig` runs it last, after
  security-api's and hub's, in every profile. Migrations so far:
  `V1__finance_lookups.sql`, `V2__finance_transactions.sql` and
  `V3__finance_owner_app_users.sql`. V2 needs **PostgreSQL 15+** for
  `ON DELETE SET NULL (recurring_id)`. V3 needs hub's `app_users` (hub V3),
  which is why the finance set runs last.
- **Ownership.** Owners are `app_users` rows
  ([below](#ownership-identity-sec-06-phase-b)). Every repository finder
  takes the caller's user id from the JWT. Another user's id answers 404. `UserScopedRepositoryArchTest`
  enforces it at build time, with no exemptions: each repository method
  must take and use `userId`, and nothing may call an inherited owner-blind
  method (`findById`, `findAll`, `count`, `deleteById`, …).
- **Duplicate names.** A name the user already has (ignoring case)
  answers 409. The service pre-checks it, and the unique index
  `(user_id, lower(name))` backs it up. The index violation is recognized
  by SQLState too, because Hibernate can't parse constraint names from a
  non-English Postgres server.
- **References are the owner's own.** A transaction can only point at its
  owner's category, payment method or recurring rule. The service checks
  this (404 otherwise), and composite foreign keys `(x_id, user_id)` back
  it up in the database. The category's type must fit the transaction.
- **Deletes.** A category or payment method still used by transactions
  or recurring rules answers 409 with the counts, in Luyra's wording.
- **Money** is `BigDecimal` ↔ `NUMERIC` end to end:
  - KRW is whole won (`NUMERIC(14,0)`).
  - USD keeps its original amount (2 decimals) and rate (6 decimals).
  - A USD entry's KRW is computed once, in `KrwConverter`, as
    `original × rate` with `HALF_UP`. Any KRW figure the client sends
    for a USD entry is ignored.
  - This can be ₩1 above Luyra's floating-point result at an exact half
    (D-7). `KrwConverterTest` pins that case.

## Ownership identity (SEC-06 Phase B)

Status (2026-12-04): **merged to `main` (#68, merge `5dbfa2a`).** Before
the merge it was applied only to local test schemas. Railway deploys `main`
automatically, so the sandbox has probably run finance V3 since. That is
**not verified**: check `flyway_finance_schema_history` read-only before
relying on it. No flag changed and no Luyra data was touched. The
Supabase-side rollout it depends on (Phase C) is **not applied and not
enabled**: see [Auth V2 § Phase C](auth-v2.md#supabase-rollout-sec-06-phase-c--not-applied-not-enabled).

Every Finance row's `user_id` references `app_users(id)`. That table is the
identity anchor hub V3 created for the Inbox: a UUID and a timestamp, no
credentials, and it does not grant admission. It used to reference
security-api's `users(id)`, so a Supabase-only member (no `users` row) could
not write.

**Finance V3** (`V3__finance_owner_app_users.sql`) runs as one transaction:

1. It locks the four tables against writes. Reads still work.
2. It stops, changing nothing, if any finance owner is not in `users` or
   any of the four `<table>_user_id_fkey` constraints is missing or doesn't
   reference `users`.
3. It backfills one `app_users` row per distinct owner across the four
   tables (`INSERT … SELECT … UNION … ON CONFLICT DO NOTHING`). Owners who
   already have a row keep it untouched.
4. It drops and re-adds the four keys against `app_users`, validated
   against every existing row.

It never deletes, truncates or rewrites a row. The composite keys, the
`UNIQUE (id, user_id)` constraints and every index stay as they were.

**`ON DELETE CASCADE` is kept, now from `app_users`:**

- Deleting an `app_users` row removes that owner's Finance in all four
  tables in one statement, and their Inbox too.
- Hard-deleting a legacy `users` row no longer touches Finance. The
  application only soft-deletes accounts (`deleted_at`), and account
  deletion is outside Auth V2's scope.

**Services.** The three create paths are `FinanceCategoryServiceImpl`,
`FinancePaymentMethodServiceImpl` and `FinanceTransactionServiceImpl`. Each
calls `AppUserRepository.ensure(userId)` first, inside its own
`@Transactional`, so a refused create leaves no anchor row behind. Updates,
deletes and bulk actions only touch rows the caller already owns, so they
don't need the call. **Recurring rules have no write path yet (Phase 5).**
Their create service must call `ensure` the same way.

**Verification.** Run `scripts/finance-owner-migration/verify-owners.sql`
before and after the migration and compare the two outputs. The script is
read-only. That folder's README explains the migration's SQL and the
rollback.

**Tests:**

- `FinanceOwnerMigrationIntegrationTest` runs the real migrations in a
  throwaway schema, with synthetic legacy rows at finance V2. It checks that
  V3 keeps every row, owner and checksum, keeps the composite keys and
  indexes, and backfills exactly the Finance owners. It also checks the
  new cascade behaviour.
- The same test checks that V3 stops and rolls back on an orphan owner, on
  a renamed key, and on a failure after the backfill and three re-pointed
  keys.
- `FinanceOwnerAnchorIntegrationTest` covers a Supabase-only owner, repeated
  `ensure` calls, and a refused first create leaving no anchor row.
- `FinanceSupabaseIntegrationTest` covers Supabase-only members over HTTP,
  including their isolation.
- The legacy-auth tests (`FinancePilotOffLegacyAuthTest`,
  `FinancePilotOnFinanceOffLegacyAuthTest`) run unchanged.

## Plan of record

The migration of Luyra finance into this module is prepared in
[`docs/finance/`](finance/README.md). That folder holds the current
architecture, schema, API contract, identity and data-migration plan,
phased implementation plan, and open decisions. Phase 0 (preparation) is
written. **No implementation phase is approved yet.**

Key facts:

- **Where the data lives today.** Finance records are in **Luyra's Neon
  database** (`finance_*` tables), with no row-level security. Identity
  comes from Supabase Auth. An earlier version of this page said the
  records were in Supabase under RLS; that was wrong.
- **Ownership and API contract:**
  [`finance/API-CONTRACT.md`](finance/API-CONTRACT.md). It keeps Luyra's
  paths and field names, with an `ApiResponse` adapter on the client.
- **User mapping:**
  [`finance/AUTH-AND-DATA-MIGRATION.md`](finance/AUTH-AND-DATA-MIGRATION.md).
  Each user is verified and mapped; UUID parity is never assumed.
- **Authorization.** Every query is scoped to the caller's user id.
  Referenced ids are ownership-checked and backed by composite FKs.
  Another user's ids answer 404.
- **Money.** `NUMERIC` / `BigDecimal`. KRW is canonical and in whole won;
  USD keeps its original amount and rate.
- **Reconciliation and rollback.** See the data-migration doc §6–8.

The first slice is Phase 1a in
[`finance/IMPLEMENTATION-PLAN.md`](finance/IMPLEMENTATION-PLAN.md#recommended-first-task).
It covers module groundwork plus categories and payment methods.
