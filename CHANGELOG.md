# Changelog

All notable changes to this project are documented here. Format loosely
follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); this
project has no released versions yet, so everything lives under
`[Unreleased]`.

## [Unreleased]

### Added
- SEC-06 Phase B: Finance ownership moves from security-api's `users` to
  the `app_users` anchor.
  - `V3__finance_owner_app_users.sql` locks the four finance tables and
    stops (rolling back) on an owner missing from `users` or an unexpected
    key.
  - It backfills one `app_users` row per distinct finance owner
    (`UNION … ON CONFLICT DO NOTHING`), then re-points the four `user_id`
    keys, still `ON DELETE CASCADE` and validated against every row.
  - Composite keys, unique constraints and indexes are unchanged, and no
    row is deleted.
  - The category, payment-method and transaction create services call
    `AppUserRepository.ensure` first, in their own transaction, so a
    Supabase-only member can write Finance.
  - Behaviour change: a hard `DELETE` of a `users` row no longer cascades
    to Finance; deleting the `app_users` row does.
  - Read-only before/after check: `scripts/finance-owner-migration/verify-owners.sql`.
  - Tests:
    - the migration on synthetic legacy data in a throwaway schema (row,
      owner and key preservation, plus three fail-and-roll-back cases);
    - Supabase-only writes, repeated `ensure`, and rollback of a refused
      create;
    - Supabase-only isolation over HTTP.
  - No flag change, no data import, no deployment.
- SEC-06 Phase A: Finance (`/api/finance/**`) can move onto the Auth V2
  chain behind its own flag, `HUB_SUPABASE_FINANCE_ENABLED`, which also
  needs `HUB_SUPABASE_AUTH_ENABLED` (startup fails otherwise). Both default
  to off, and production keeps them off. With both on, Finance takes
  Supabase tokens only, with the same per-request admission as the Inbox
  (a temporary sandbox reuse that doesn't settle PUB-03) and "aal2 if the
  user has a verified authenticator":
  - an `aal1` session asks the web repo's `kori_mfa_requirement_met()` as
    the caller (publishable key plus the caller's own token);
  - only a JSON `true`/`false` counts; any other answer is a 503;
  - there is no cache.
  With the flag off, Finance stays on security-api's JWT exactly as before.
  Finance controllers now take the caller from `HubCurrentUser`
  (`HubRouteGroup.FINANCE`). No migration, no data change. Tests:
  - every Finance endpoint against every gate;
  - Alice/Bob isolation;
  - suspension and MFA enrolment applying on the next request;
  - legacy and Supabase paths under each flag combination.
- SEC-05b: one current-user resolver and a route-group registry for the Auth
  V2 chain in hub-api. `HubRouteGroup` declares each group's paths, method and
  assurance (`SESSION` aal1, `INBOX` aal2); `HubSupabaseSecurityConfig` builds
  its matcher and rules from it instead of a hard-coded array.
  `HubCaller.inboxUserId` became `HubCurrentUser.requireUserId(auth, group)`,
  used by the Inbox and the session probe; it re-checks membership and the
  group's assurance (403 otherwise, never a 500 on a bad subject). No route,
  status code or response changes; Finance and Vault untouched. Tests:
  resolver and registry unit tests, and pilot cases proving lifecycle
  statuses other than `approved` are 403 with nothing written, an unverified
  identity without membership is 403 whatever its `user_metadata` claims, a
  body `userId` is ignored, and Inbox search never returns another user's
  items.
- Auth V2 pilot in hub-api (`docs/auth-v2.md`), **off by default**
  (`HUB_SUPABASE_AUTH_ENABLED`): a separate, precedence-first security chain
  for `GET /api/hub/session` (new probe) and `/api/hub/inbox-items/**` that
  accepts Supabase access tokens only; per-request H-Space admission read
  from Supabase's Data API with the caller's own token (403 / 503 fail
  closed); `aal2` required for the Inbox; no legacy-JWT fallback. With it on,
  security-api's JWT filter is no longer also registered in the servlet
  container. Inbox owner now resolved by `HubCaller` (one token kind per
  configuration). 18 integration tests against a loopback JWKS/Data API stub
  and real Postgres, plus config tests.
- hub migration `V3__app_users.sql` (decision H4, proposed): `app_users`
  anchor; `inbox_items.user_id` references it instead of `users`, so a
  Supabase-only user can own items without a password row. Deleting a legacy
  `users` row no longer cascades to inbox items.
- `scripts/auth-v2-local/fake-supabase.mjs`: dev-only loopback stub (JWKS,
  admission read, synthetic tokens) for running the pilot locally.
- `supabase-auth` library module (`docs/supabase-auth.md`): engineering-api's
  Supabase access-token verification, extracted so other modules can reuse
  it. `SupabaseJwtDecoders`, `SupabaseAuthenticationConverter`
  (`SUPABASE_USER`, plus `SUPABASE_MFA` for `aal2`) and `SupabaseSession`.
  No project dependencies and no secrets. engineering-api uses it; its 32
  tests passed unchanged after the extraction.

### Changed
- Token-verification hardening (A1-H, behaviour change, applies to
  engineering-api too): `exp` is now required, and the issuer must be
  `https` (plain `http` only on loopback), without query/fragment/user
  info. Tests added for nbf skew, audience arrays, malformed timestamps,
  header `jku`/`x5u`/`jwk` never being followed, and key rotation /
  unknown `kid` / JWKS outage against a loopback key server.
- `engineering-api` project registry (S2 of `docs/engineering-api.md`):
  `/api/engineering/projects` CRUD over a new `projects` table (Flyway V2),
  scoped by the owner's Supabase user id and guarded at build time by
  `UserScopedRepositoryArchTest`; per-owner unique slugs, optimistic
  locking, allowlisted request bodies, matching database CHECK constraints.
  First MapStruct mapper in the repo.
- `engineering-api` module (port 8085): the owner-only Engineering Hub,
  slice S1 of `docs/engineering-api.md`. Depends on `api-core` only and
  verifies Supabase access tokens against the project's JWKS (ES256/RS256
  only, issuer, audience, expiry), then requires an allowlisted owner with an
  `aal2` session. Own schema `engineering` and Flyway history; first endpoint
  `GET /api/engineering/session`. CI builds and smoke-tests its image.
- Quick Capture Inbox API in `hub-api` (`/api/hub/inbox-items`, migration
  `V2__inbox_items.sql`), the pilot area of `docs/spring-migration-plan.md`.
  Originally built as a separate `hspace-api` module (V100 in the shared
  Flyway history); folded into `hub-api` so there's one product module and
  its migrations can't block `security-api`'s. Not cut over yet.
- hub-api deployment: the `Dockerfile` builds any module (`MODULE` build
  arg, port 8080 in every image); CI builds, smoke-checks and publishes a
  `hub-api` image next to `security-api`; `deploy/compose.prod.yaml` runs it
  opt-in (compose profile `hub`, 640 MB) and Caddy routes `/api/hub/*` to it.
  hub-api now exposes the same detail-free health endpoints and hides API
  docs in prod. Runbook: `docs/deploy-vps.md` §15.
- `hub-api` module (port 8084, `/api/hub/**`) with the H-Vault backend
  (`/api/hub/vault`): a per-user keyset holding the wrapped vault key and
  encrypted items, stored as browser-made v2 ciphertext only, with MFA
  required, owner-only access (another user's item is 404), optimistic
  versioning across devices, audit events without content, and an hourly
  purge for deleted accounts. Own Flyway migrations and history table.
  Design and the gates before real passwords: `docs/vault-design.md`.
- `security-api`: malformed or unexpected JSON bodies answer 400 instead of
  500; `BusinessException` responses carry their specific message in
  `status.message`; writes to `/api/hub/vault/keyset` and
  `/api/hub/vault/reset` are rate-limited like the auth endpoints.
- `api-core` can be published as `com.henheang:api-core`
  (`./gradlew :api-core:publishToMavenLocal`) for reuse by other APIs.
- `local` / `dev` / `test` / `prod` Spring configuration profiles for
  `common-api`, `security-api`, and `todoapi`.
- Spotless (Google Java Format), Checkstyle, PMD, and JaCoCo, wired into
  every module via the root `build.gradle`.
- GitHub Actions CI (`.github/workflows/ci.yml`): full `./gradlew clean build`
  against a real Postgres service container on every push/PR to `main`.
- `.editorconfig`, `.env.example`, `ROADMAP.md`, `SECURITY.md`,
  `CONTRIBUTING.md`, `LICENSE` (MIT), this `CHANGELOG.md`.
- Docker support for `security-api`: a multi-stage `Dockerfile` (non-root
  JRE 17 runtime with a built-in healthcheck) and `compose.yaml` that runs
  it with PostgreSQL 16 via `docker compose up --build` — see
  `docs/build-and-run.md`.
- Public `/actuator/health` (plus `/liveness` and `/readiness`) in
  `security-api` for container healthchecks; it checks the database, hides
  details, and no other actuator endpoint is exposed.
- CI `image` job: builds the `security-api` image and smoke-tests it against
  Postgres on every PR; on `main` and `vX.Y.Z` tags it publishes to GHCR
  (`latest`, `sha-<commit>`, version tags) and records the verified digest.
- `deploy/`: production stack for one small VPS (1 vCPU / 2 GB) —
  `compose.prod.yaml` runs the CI image (pinned by digest) behind Caddy for
  automatic HTTPS against an external managed PostgreSQL (Neon or
  Supabase), with only Caddy publishing ports, the `prod` profile, no
  default secrets, a 768 MB API memory limit and capped container logs.
  Step-by-step runbook (endpoint choice, migrations, backups, rollback,
  monitoring): `docs/deploy-vps.md`.
- Dependabot (`.github/dependabot.yml`): weekly update PRs for Gradle,
  GitHub Actions, Dockerfile base images and `compose.yaml`; minor/patch
  bumps are grouped, and Java (Temurin) and Postgres major bumps are skipped.

### Changed
- **One deployed H-Space app.** `hub-api` now serves auth (it already embedded
  all of `security-api`) plus every product area: `finance-api` moved into it
  (package `com.henheang.financeapi` and its migration history unchanged) and
  the sample `open-api` module was removed. Two apps deploy instead of up to
  four: `hub-api` and `engineering-api`. `HubFlywayConfig` migrates security,
  then hub, then finance at start-up in every profile, so there's no longer a
  deploy order between modules. The Docker image and Railway default to
  `hub-api`; CI no longer builds a `security-api` image.
- Auth settings live once in `security-api.yml` / `security-api-{profile}.yml`
  (formerly `application*.yml`), imported by both apps. `hub-api` and
  `finance-api` used to carry partial copies that had drifted: `hub-api` was
  missing ~30 auth keys and ran them on code defaults (no Google client ids,
  no owner email, ...).
- Deployment moved from the VPS to Railway (2026-11-25): new runbook
  `docs/deploy-railway.md`; `docs/deploy-vps.md` and `deploy/` are marked
  retired and kept for reference; `AGENTS.md` and `docs/build-and-run.md`
  point at Railway. h-space-api is a sandbox there with its own database.
- Docs: H-Vault status brought up to date — hub-api deployed and the vault
  live in production since 2026-11-01, ahead of the independent review, which
  is still open (`docs/vault-design.md` §1, §10, §13; `CLAUDE.md` gate note).
  `README.md` and `.claude/rules/architecture.md` list `hub-api`;
  `docs/deploy-vps.md` §15 now says to `caddy reload` after a `Caddyfile`
  change.
- `prod` profile: Hikari pool of 5 with min-idle 1 (`DB_POOL_MAX_SIZE`,
  `DB_POOL_MIN_IDLE`), and TLS to the database required by default
  (`sslmode=require`).
- Image: heap sized at 60% of the container limit (was 75%) with a metaspace
  cap and exit on OOM; the healthcheck calls `/actuator/health/liveness`, so
  it no longer queries the database (and keeps a scale-to-zero Neon
  database asleep), and `wget` is installed if the base image lacks it.
- CI's image smoke check boots the `prod` profile under a 768 MB limit
  against a TLS-only Postgres, and checks the container healthcheck passes
  and every JDBC session is encrypted.
- Renamed the shared library module `common-api` to `api-core` and its
  package `com.henheang.commonapi` to `com.henheang.apicore`.
- Deduplicated per-module `build.gradle` files — group/version/plugins/
  repositories/test dependencies now live once in the root `build.gradle`;
  shared dependency versions (mapstruct, springdoc, jjwt) centralized via an
  `ext` block instead of being repeated as literals in three places.
- Unified module versions to `0.0.1-SNAPSHOT` (previously `common-api`/
  `security-api` were `1.0-SNAPSHOT` while `todoapi`/root were
  `0.0.1-SNAPSHOT`).
- `README.md` rewritten to document profiles, secrets handling, and the new
  quality tooling.

### Fixed
- The Neon database never scaled to zero, so the free plan's compute hours
  ran out mid-month (2026-11) and every query got HTTP 402. The `prod`
  connection pools kept one idle connection each (`minimum-idle: 1`), and
  Hikari pings an idle connection every 2 minutes — inside Neon's 5-minute
  suspend window. `security-api`, `hub-api` and `finance-api` now default to
  `minimum-idle: 0` with a 60s `idle-timeout` (`DB_POOL_MIN_IDLE`,
  `DB_POOL_IDLE_TIMEOUT`), so the pool empties when the API is quiet.
- `gradlew` was committed without its executable bit, so `./gradlew` failed
  with "permission denied" on Linux/macOS checkouts, including CI.
- `todoapi`'s test class was incorrectly annotated `@SpringBootApplication`
  in addition to the real `TodoapiApplication`, causing Spring Boot to find
  two boot configuration classes and fail context loading in tests.
- `todoapi`'s `OpenApiConfig` and `security-api`'s `OpenApiConfig` collided
  as Spring bean names (`openApiConfig`) once `todoapi` component-scans
  `security-api`'s package — gave `todoapi`'s config bean an explicit,
  distinct name.
- `security-api` answered `500` for any URL with no handler (e.g. a typo or
  a scanner probing `/wp-admin`) because the catch-all exception handler
  swallowed Spring's `NoResourceFoundException`; it now answers `404` in
  the usual `ApiResponse` envelope.

### Security
- `PATCH /api/users/{id}`: only an admin can change an account's `email` or
  `email_verified`. A user could previously change these on their own
  account, which the owner-admin rule would have honoured. The email
  uniqueness check is now case-insensitive.
- Removed hard-coded JWT secrets and database passwords from
  `common-api`, `security-api`, and `todoapi`'s `application*.yml` files;
  all secrets now come from environment variables with no insecure
  fallback defaults outside the `local`/`test` profiles.
- `security-api/src/main/resources/application-local.yml` (previously
  committed with a real-looking secret) is no longer tracked by git. See
  [SECURITY.md](SECURITY.md) for the historical-exposure note and rotation
  guidance.
- Rate limiting and audit/login-history IPs no longer trust the first
  `X-Forwarded-For` entry, which the caller controls — sending a new value
  per request bypassed the per-IP limit on login, MFA and email-code
  endpoints and forged the logged IP. The client IP now comes from Tomcat's
  `RemoteIpValve` (`server.forward-headers-strategy: native`), which only
  honours the header from a trusted (private/loopback) proxy.
- Swagger UI and the OpenAPI spec are off in the `prod` profile
  (`API_DOCS_ENABLED=true` turns them on temporarily); other profiles are
  unchanged.
