# Auth V2 pilot — Supabase sessions on hub-api's session probe and Inbox

Status (2026-11-27): **merged (#58, `7c3adf0`) and deployed to the Railway
sandbox with the pilot OFF.** Railway deployment `eb51177a` succeeded: hub-api
started on `prod` with no errors, the pilot and the old Supabase bridge both
off. `V3__app_users.sql` is **confirmed applied**, checked read-only on the
sandbox's database (Neon project `h-space-api-railway-sandbox`, database
`jwt_auth`): `flyway_hub_schema_history` has `3 | app users | success = true`,
installed 2026-11-27 04:23:54 UTC during that deployment, and
`inbox_items_user_id_fkey` now references `app_users`. Both tables were empty
at the time. (`prod` logs at WARN, so these Flyway lines never appear in the
Railway logs; the queries used were:)

```sql
select version, description, success from flyway_hub_schema_history order by installed_rank;
select confrelid::regclass from pg_constraint where conname = 'inbox_items_user_id_fkey';
```

The service has no public domain,
and no live Supabase change was made (`kori_app_access` is not applied).
Codex review findings fixed before merge: the admission reply is bounded
including its body (`e7639e4`), and the Inbox import runbook anchors owners
in `app_users` (`572e20d`). Design source: the owner's vault notes "API
Migration" 10 (spec), 11 (test plan), 05 (contracts), 08 (decisions).
"Auth V2" is a design revision, not a package upgrade.

## What it is

With `HUB_SUPABASE_AUTH_ENABLED=true`, a second security chain in hub-api owns
exactly `GET /api/hub/session` and `/api/hub/inbox-items/**`. It accepts **only**
Supabase access tokens (the web app's own session) and runs four separate gates
before any controller:

| # | Gate | Where | Failure |
|---|---|---|---|
| 1 | Token: ES256/RS256 from `<HUB_SUPABASE_URL>/auth/v1/.well-known/jwks.json`, exact issuer, `aud` contains `authenticated`, `exp` required, 60 s skew, and **no `client_id`** (a token issued to an OAuth client such as an MCP connector is not a session, SEC-05a) | `supabase-auth` `SupabaseJwtDecoders` | 401 |
| 2 | Subject: `sub` is a canonical UUID, 8-4-4-4-12 hex (`SUPABASE_USER`) | `SupabaseAuthenticationConverter` | 403 |
| 3 | Admission: the caller's own `kori_app_access` row is exactly `approved`, read **on every request** through Supabase's Data API with the publishable key + the caller's own bearer token (no service key, no cache) | `HubAdmissionFilter`, `SupabaseDataApiAdmissionClient` | 403 not admitted / 503 authority unavailable |
| 4 | Assurance: Inbox needs `aal2` (`SUPABASE_MFA`, decision H12); the probe accepts `aal1`; Finance (own flag) needs `aal2` if the user has a verified authenticator, asked per request (SEC-06, below; 503 if unanswerable) | `HubRouteGroup` (declared), `HubSupabaseSecurityConfig` (enforced) | 403 (MFA message) |
| 5 | Ownership: the controller takes the caller only from `HubCurrentUser` (member + the group's assurance re-checked, else 403); every Inbox query is scoped by that id; another user's item is 404 | `HubCurrentUser`, `InboxItemServiceImpl` | 404 |

**Route groups (SEC-05b).** `HubRouteGroup` is the one place the chain's paths,
method and assurance are declared: `SESSION` (`GET /api/hub/session`, `aal1`) and
`INBOX` (`/api/hub/inbox-items/**`, `aal2`). The chain builds its matcher and
rules from it, and `HubCurrentUser.requireUserId(auth, group)` re-checks the same
assurance in the controller, so a routing mistake can't become access. Moving
another area onto Supabase identity is one new group plus its controllers calling
`HubCurrentUser`, with its own isolation tests. Finance can join behind its own
flag (`FINANCE`, SEC-06 Phase A, [below](#finance-on-the-pilot-chain-sec-06-phase-a));
Vault is not on it and keeps security-api's chain. Admission still grants only the exact
`approved` status: every other value, including the public-registration
lifecycle names (`provisioning_pending`, `deletion_pending`, `deleted`, even
`active`), is 403 until the membership model (PUB-03) is decided.

A feature flag selects the path; it never relaxes a gate. With the pilot on
there is **no legacy-JWT fallback** on these paths (a valid security-api JWT
gets 401), and a Supabase token gets nothing on legacy routes (`/api/auth/**`,
`/api/hub/vault/**`, and `/api/finance/**` unless Finance's own flag is on, keep
security-api's chain). With the pilot off, nothing here is active and the
Inbox and Finance work exactly as on `main`.

Errors use the usual `ApiResponse` envelope with `requestId`; messages are fixed
text (no token, exception or library detail). Tokens and admission replies are
never logged.

### Session probe

`GET /api/hub/session` → `200 {userId, aal ("aal1"|"aal2", unknown is reported
as aal1), expiresAt, mfaRequiredForInbox: true}`. Nothing else: no claims,
email, profile or factors.

### Inbox contract

Unchanged from `main`: create/delete answer **200** with the envelope (not
201/204); no `version` field and no 409; PATCH absent = unchanged, explicit null
clears a nullable field.

## Finance on the pilot chain (SEC-06 Phase A)

Status (2026-12-04): **merged to `main` (#67, merge `6e2123c`). Off
everywhere, and production keeps it off.** Nothing is connected to Neon
`luyra` and no Finance data has moved. Phase B (ownership) is merged too,
[below](#finance-on-the-pilot-chain-sec-06-phase-a). The Supabase objects
this phase calls are not applied ([Phase C](#supabase-rollout-sec-06-phase-c--not-applied-not-enabled)),
so turning the flags on today would answer 503 on every pilot route.

Owner decisions (2026-12-03):

1. **MFA.** Option A: aal2 if the user has a verified authenticator. This
   reuses the web repo's `kori_mfa_requirement_met()` and fails closed.
2. **Membership.** The same `approved` admission as the Inbox, for the
   sandbox pilot only. It does not settle PUB-03 or public-registration
   policy.
3. **Flags.** Finance has its own flag, `HUB_SUPABASE_FINANCE_ENABLED`, and
   it also needs the master pilot flag. Both are off by default, and there
   is no fallback between legacy and Supabase auth in either direction.

`HubRouteGroup.FINANCE` (`/api/finance`, `/api/finance/**`, assurance
`AAL2_IF_ENROLLED`) is owned by the chain only when both flags are on.
`HubSupabaseAuthProperties.consistentFlags()` refuses to start with the Finance
flag on and the pilot off. Gates 1–3 and 5 are the same as the Inbox's. Gate 4
for Finance works like this:

- After admission, `HubAdmissionFilter` decides the MFA requirement, on
  Finance routes only.
- An `aal2` token meets it at once, with no lookup.
- For an `aal1` token, the filter calls
  `POST <HUB_SUPABASE_URL>/rest/v1/rpc/kori_mfa_requirement_met` with body
  `{}`, the publishable key, and the caller's own bearer token. The same
  bounded client as admission makes the call: same deadline, a 4 KiB reply
  cap, no redirects, and nothing logged.
- The function answers for the caller only. A JSON `true` grants
  `HSPACE_MFA_REQUIREMENT_MET`. A JSON `false` is a 403 with the MFA
  message. Anything else is a 503, never "no authenticator": an error, a
  404 (function not applied), a non-boolean, a quoted `"true"`, `null`, or a
  timeout.
- Nothing is cached, so a newly added authenticator applies on the next
  request.
- The authorization rule requires member plus `HSPACE_MFA_REQUIREMENT_MET`.
  `HubCurrentUser` re-checks both in the controller.

**The function (reviewed in `h-space`,
`apps/web/supabase/migrations/20261121120000_require_mfa_when_enrolled.sql`).**

- Definition: `security definer`, `stable`, `set search_path = ''`.
- Body: `coalesce(auth.jwt()->>'aal','') = 'aal2' or not exists (select 1
  from auth.mfa_factors f where f.user_id = auth.uid() and f.status =
  'verified')`.
- Grants: execute is revoked from `public` and `anon` and granted to
  `authenticated`.
- It takes no argument, so it can't be asked about another user.
- An anonymous caller is refused, and a bad token is rejected by PostgREST.
- Its search path is empty, so a planted object can't shadow
  `auth.mfa_factors`.
- `20261203120000_contain_cross_user_rpcs.sql` doesn't change it.
- **Not verified:** whether this migration is applied in the live Supabase
  project. A missing function answers 404, which hub-api treats as 503, so
  it fails closed rather than open.

**Data: Phase B (finance V3).** Phase A left Finance's tables referencing
security-api's `users`, so a Supabase-only member's first write answered 409.
Phase B is merged to `main` (#68, merge `5dbfa2a`, 2026-12-04). Before the
merge it was applied only to local test schemas. Railway auto-deploys
`main`, but whether the sandbox has applied finance V3 is not verified yet.
Its details are in
[Finance § Ownership identity](finance-api.md#ownership-identity-sec-06-phase-b):

- `V3__finance_owner_app_users.sql` re-points the four `user_id` keys to
  `app_users`.
- The category, payment-method and transaction create services call
  `AppUserRepository.ensure` in their own transaction.
- A Supabase-only member can now use all of Finance, and a member with a
  `users` row is unaffected.

It changes no flag and moves no Luyra data. The Luyra data move is still
not started.

**Tests.**

- `FinanceSupabaseIntegrationTest` (both flags on, 18 tests) runs every one
  of the 15 Finance endpoints against:
  - no token, a legacy security-api JWT, and eight malformed or foreign
    tokens: 401, with no lookup;
  - not admitted, suspended or another status: 403, with no MFA lookup;
  - admission unavailable: 503;
  - enrolled at `aal1`: 403 with the MFA message, nothing written.
- It also checks that:
  - a member without an authenticator can use Finance at `aal1`;
  - `aal2` never triggers the MFA lookup, even when the function would
    fail;
  - every unusable function answer is a 503;
  - the function is asked with the caller's own token;
  - suspension and enrolment apply on the next request;
  - Alice and Bob are isolated across lists, analytics, suggestions,
    PATCH, DELETE, bulk and cross-user references;
  - an owner named in the body is ignored;
  - nothing widens on `/api/auth/**` or the Vault;
  - error bodies leak no internals;
  - two Supabase-only members (no `users` row) can create categories,
    payment methods and transactions, get one `app_users` row each, and stay
    isolated from each other, cross-user references included (Phase B; this
    replaced the Phase A test that expected a 409).
- `FinancePilotOffLegacyAuthTest` and
  `FinancePilotOnFinanceOffLegacyAuthTest` cover the flag-off cases: every
  endpoint works with a legacy JWT, and a Supabase token gets 401 with no
  lookup. With the pilot on, the session probe still accepts that same kind
  of token.
- All existing Finance tests run unchanged with the flags off.

**Not proven here:**

- the live Supabase project (function applied, grants, keys);
- real browser sessions;
- the web client calling Spring for Finance (not built: `apps/web` still
  calls Next.js → Neon `luyra`);
- any production setting.

**Disable:** unset `HUB_SUPABASE_FINANCE_ENABLED` and restart. Finance returns
to security-api's chain, and the Inbox pilot is unaffected.

## Supabase rollout (SEC-06 Phase C) — NOT APPLIED, NOT ENABLED

Status (2026-12-04): **preflight only.** Nothing is applied to the shared
Supabase project and no flag has changed. The owner read the live state on
2026-12-04: `kori_app_access` and `kori_mfa_requirement_met()` don't exist,
73 `public` tables have RLS enabled, and none of the three migrations below
is applied. With the flags on today, every pilot request would get 503:
both reads answer 404, and hub-api treats a 404 as "unavailable", never as
approval.

Migrations, all in `h-space` `apps/web/supabase/`, all authored and none
applied:

| Order | File | Gives | Spring needs it for |
|---|---|---|---|
| 1 | `20261121120000_require_mfa_when_enrolled.sql` | `kori_mfa_requirement_met()`, and a restrictive policy on **every** RLS table in `public`, Orbit's included | Finance gate 4 at aal1 |
| 2 | `20261127120000_kori_app_access.sql` | the admission table, readable for the caller's own row at aal1 | gate 3, every pilot route |
| — | `20261203120000_contain_cross_user_rpcs.sql` (SEC-RPC-1) | containment of five Orbit SECURITY DEFINER RPCs | nothing. A separate change that needs Orbit's review |

**Ordering hazard (H6): fix approved 2026-12-04, on `h-space` branch
`fix/h6-mfa-exclude-admission`, not merged or applied.** As merged on `main`,
migration 1 adds its policy to every RLS table that exists when it runs.
Two cases make it run after migration 2: a fresh install in the wrong
order, or any later re-run. Either way `kori_app_access` gets the policy,
and an account with an authenticator reads no row at aal1. Spring answers
that with a **403 "not admitted"**, not a 503, and the web gate turns the
user away before the code step.

The fix makes migration 1 skip `kori_app_access`. It also removes the
policy from that table if an older version had added it. Either order and
any re-run are then safe. Locally, `kori_app_access.test.sh` passes 14/14
against the fix, including a reverse-order run and a repair of a covered
table.

**What the database still doesn't enforce, even after 1 and 2.** These gaps
were found in this preflight. Each one is proven on a local cluster:

- **Admission is enforced only in Spring and the web UI, not in RLS.** A
  suspended user, and an Orbit user who was never admitted, can still read
  and write their own `kori_*` rows directly through the Data API. They
  can't reach anyone else's rows. "Suspended users lose access" therefore
  holds only for traffic that goes through hub-api or the web gate.
- **SECURITY DEFINER functions skip the MFA rule.** At aal1, an enrolled
  account can still reach its own data through any definer RPC that reads
  `auth.uid()`'s rows (Orbit's RPCs, and any `kori_*` RPC).
- **A table created later doesn't get the MFA policy** unless its migration
  adds it, as the web repo's house style requires.
- **Orbit is affected.** The policy covers Orbit's tables, so an account
  with a verified factor sees nothing in Orbit at aal1. That includes a
  person who enrolled in H-Space and also uses Orbit.

**Local results (2026-12-04, throwaway PostgreSQL 18 clusters on
127.0.0.1, synthetic users, never the live database):**

- `kori_app_access.test.sh`: 13/13 checks passed.
- `cross_user_rpcs.test.sh`: 42/42 checks passed, including rollback and
  re-apply.
- `require_mfa_when_enrolled.test.sh`: 15/15 checks passed, but only from a
  copy changed from a unix socket to 127.0.0.1. The repo script as written
  fails on Windows at `pg_ctl` start.
- A supplementary script (not in the repo): 24/24 checks passed. It covered
  reverse ordering, the exact RPC call Spring makes at aal1 and aal2,
  suspended and never-admitted users, the definer bypass, a later table,
  Orbit at aal1, and the MFA rollback.

**Rollback.**

- Migration 1: the commented block at its end. Drop the policies first,
  then the function. Postgres refuses the other order. Afterwards Finance
  at aal1 gets 503, and the password-only exposure of enrolled accounts
  returns.
- Migration 2: there is **no rollback file**. Unset the flags first, then
  `drop table public.kori_app_access`. That deletes every admission
  decision, so export the rows first.
- SEC-RPC-1: `rollbacks/20261203120000_contain_cross_user_rpcs.down.sql`,
  tested. It reopens the cross-user reads.

**Gates before applying anything:**

1. A read-only count of verified factors, split into H-Space and Orbit
   users.
2. Orbit's sign-in either steps up to aal2, or is accepted as losing data
   access for enrolled accounts.
3. The H6 fix (`h-space` `fix/h6-mfa-exclude-admission`) is merged before
   either migration is applied.
4. Each change is applied on a Supabase branch or staging project first.
5. An explicit, owner-vetted UUID list exists for the admission seed (H13 /
   PUB-03).
6. A `lock_timeout` is set for migration 1, which takes an exclusive lock on
   all 73 tables in one transaction.

## Isolation from security-api

- `HubSupabaseSecurityConfig` is `@Order(HIGHEST_PRECEDENCE)` with a
  `securityMatcher` for the pilot paths only; security-api's catch-all chain
  still handles everything else.
- security-api's `JwtAuthenticationFilter` is a `@Component`, so Spring Boot
  also registered it for every request in the servlet container. With the pilot
  on, that container registration is disabled (`FilterRegistrationBean`,
  `enabled=false`); on legacy routes it still runs inside security-api's chain,
  which is where it ran first anyway, so legacy behaviour is unchanged.
- The pilot's `JwtDecoder` is not a bean (so Spring Boot's resource-server
  auto-configuration can't attach it to other chains), and `HubAdmissionFilter`
  is not a `@Component` (so it isn't registered globally).
- `security-api` component scanning was **not** removed: Finance, Vault,
  `BaseController`, `BaseEntity`, `GlobalExceptionHandler`, Flyway ordering and
  scheduled jobs still depend on it.

## Data: `app_users` (decision H4, proposed)

`db/hub-migration/V3__app_users.sql` adds `app_users (id, created_at)` and
re-points `inbox_items.user_id` from security-api's `users` to it, so a
Supabase-only user can own Inbox rows **without** a password row. It backfills
the owners of existing items. The Inbox service upserts the caller's own row
(`INSERT ... ON CONFLICT DO NOTHING`) on create, in both modes, only after every
gate passed.

Since finance V3 (SEC-06 Phase B) Finance's four tables reference
`app_users` too, and the Finance create services upsert the row the same way.

**Review before merge:** this migration runs whether or not the pilot is on;
deleting a legacy `users` row no longer cascades to that user's inbox items.
Applied so far only to local test schemas (`hub_api_test`, `auth_v2_local`).

`V4__inbox_item_tombstones.sql` (P1-R1, proposed, 2026-11-27) adds
`inbox_item_tombstones (id, user_id → app_users, deleted_at)`. In both modes, a
delete that passed every gate and the ownership check writes one tombstone in
the same transaction. The Inbox contract and every gate are unchanged. Purpose
and runbook: `docs/spring-migration-plan.md` (Inbox cutover runbook).

## Admission table (web repo)

`h-space` `apps/web/supabase/migrations/20261127120000_kori_app_access.sql`
(authored, **not applied**): `kori_app_access (user_id PK → auth.users, status
approved|suspended, timestamps)`, RLS select-own-row, `SELECT (user_id, status)`
to `authenticated` only, no browser writes. Deliberately **without** the
restrictive "MFA when enrolled" policy so the status is readable at aal1.
Ordering hazard: re-running `20261121120000_require_mfa_when_enrolled.sql`
after it re-adds that policy and locks MFA users out of their own status — the
migration drops it, and `apps/web/supabase/tests/kori_app_access.test.sh`
proves both the hazard and the remedy. H6 must decide how the two coexist.

## Configuration (names only)

| Variable | Default | Meaning |
|---|---|---|
| `HUB_SUPABASE_AUTH_ENABLED` | `false` | Turns the pilot chain on |
| `HUB_SUPABASE_FINANCE_ENABLED` | `false` | Also moves `/api/finance/**` onto the chain (SEC-06). Needs `HUB_SUPABASE_AUTH_ENABLED=true`, or startup fails. Off in production |
| `HUB_SUPABASE_URL` | — | Project URL; must be `https` (plain `http` only for loopback). Issuer = `<url>/auth/v1` |
| `HUB_SUPABASE_PUBLISHABLE_KEY` | — | The **publishable** key. Startup refuses `sb_secret_…` or a `service_role` JWT |
| `HUB_SUPABASE_AUDIENCE` | `authenticated` | Expected `aud` |
| `HUB_SUPABASE_ADMISSION_TIMEOUT` | `3s` | One admission read; slower = 503 (max 10 s) |
| `CORS_ALLOWED_ORIGINS` | existing | Same CORS source as security-api; must list the web origin |

Never used here: `SUPABASE_JWT_SECRET`, `SUPABASE_SERVICE_ROLE_KEY`, any
signing key. New names on purpose: the retired bridge's `SUPABASE_URL` etc. are
not reused. hub-api still needs its legacy settings (`JWT_SECRET`,
`MFA_ENCRYPTION_KEY`, …) to boot, because it still embeds security-api.

## Run it locally (synthetic only)

No real Supabase is needed or contacted. `scripts/auth-v2-local/fake-supabase.mjs`
(dev-only, binds 127.0.0.1) serves an in-memory ES256 JWKS, answers the
admission read, and mints synthetic tokens; hub-api still verifies them fully.

```bash
node scripts/auth-v2-local/fake-supabase.mjs            # :54329
./gradlew :hub-api:bootJar
SPRING_PROFILES_ACTIVE=test \
SPRING_DATASOURCE_HIKARI_SCHEMA=auth_v2_local SPRING_FLYWAY_DEFAULT_SCHEMA=auth_v2_local \
HUB_SUPABASE_AUTH_ENABLED=true HUB_SUPABASE_URL=http://127.0.0.1:54329 \
HUB_SUPABASE_PUBLISHABLE_KEY=sb_publishable_local_synthetic_only \
CORS_ALLOWED_ORIGINS=http://localhost:3000 \
java -jar hub-api/build/libs/hub-api-0.0.1-SNAPSHOT.jar   # :8084, local test DB, own schema

U=aaaaaaaa-0000-4000-8000-00000000a001
curl -X POST "http://127.0.0.1:54329/__admission?user=$U&status=approved"
T=$(curl -s -X POST "http://127.0.0.1:54329/__mint?sub=$U&aal=aal2" | jq -r .access_token)
curl -H "Authorization: Bearer $T" http://127.0.0.1:8084/api/hub/session
```

Web side: see `h-space` `apps/web/docs/auth-v2.md`.

**Disable / revert:** unset `HUB_SUPABASE_AUTH_ENABLED` (or `false`) and restart —
the pilot chain, probe and filter registration disappear. Code revert = drop
this branch. V3 is a schema change: reverting it needs a reviewed down-migration
(re-point the FK to `users` after confirming every owner has a `users` row).

## Tests (case ids from the vault test plan)

- `supabase-auth`: `SupabaseJwtDecodersTest` (extraction parity), 
  `SupabaseJwtDecodersHardeningTest` (A1-H: required exp, missing iss, aud
  arrays, nbf skew, malformed exp, https issuer, jku/x5u/jwk never followed,
  key rotation / unknown kid / JWKS outage against a loopback key server),
  `SupabaseAuthenticationConverterTest` (incl. unknown `aal`, role/scope claims).
- hub-api: `SupabasePilotIntegrationTest` — real decoder + JWKS fetch from a
  loopback stub, real Postgres: ACC-01/02/03/06/07/08, JWT-02/03/05/07/08/09,
  ISO-01/02/05/06/07/08, MFA-01/02, INBOX-02/04/07/08.
  `HubSupabaseAuthPropertiesTest` (JWT-11 for the config). All pre-existing
  hub/finance/vault/security tests run unchanged with the pilot off (ISO-04).

Not proven here: anything about the live Supabase project (signing keys, TTL,
RLS, providers), real browser sessions, Orbit, MCP/Realtime/Storage/background
actors (ACC-10–13), live session revocation (SES-05). Those stay release gates.

## A1 extraction vs. A1-H hardening

Behaviour-preserving extraction = the library + engineering-api delegating to
it (engineering-api's 32 tests passed unchanged before any hardening).
Hardening, a deliberate behaviour change to review on its own: `exp` is now
required and the issuer must be `https` (or loopback `http`). Both apply to
engineering-api too; real Supabase tokens always carry `exp` and its issuer is
https, so no legitimate caller is expected to change.

## Decisions (H1–H15) as used here

| Id | Used locally as | Status |
|---|---|---|
| H1 Supabase is the product IdP | yes | proposed, owner approval pending |
| H3 library placement | separate `supabase-auth` module, no project deps | proposed |
| H4 Inbox FK | `app_users` anchor (V3) | **merged by the owner 2026-11-27**; live in the Railway sandbox, FK re-point confirmed (see Status) |
| H5 signing keys / legacy secret | not touched; pilot refuses HS256 | live check pending |
| H6 MFA RLS migration | not applied; the MFA migration skips `kori_app_access` and removes the policy if present (Phase C) | **fix approved 2026-12-04**, on an `h-space` branch, not merged or applied |
| H9 login methods | Google/password/email code unchanged; GitHub flag-off | proposed |
| H10 registration | owner provisioning; no signup endpoint added | proposed |
| H12 pilot MFA | Inbox requires aal2 | proposed |
| H13 admission | `kori_app_access`, per-request, caller token; enforced in Spring/web only, not in RLS (Phase C) | proposed, table not applied |
| H14 TTL / revocation | not changed; admission per request; no live session check | pending (Orbit) |
| H15 GitHub callback | isolated PKCE client on the web side, flag-off | proposed, provider not configured |
| H2, H7, H8, H11 | out of this change | unchanged |
