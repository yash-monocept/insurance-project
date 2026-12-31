# Testing

| Layer | Command | Suites | Tests |
|---|---|---|---|
| Backend (Spring Boot) | `cd backend && mvn test` | 48 | 323 |
| Lambda bridge module | `mvn -f infra/lambda/pom.xml test` | 1 | 8 |
| Contract fixtures | `cd docs/contracts/partner-integration && python validate_fixtures.py` | - | 17 fixtures, 0 failures |
| Frontend (React) | `cd frontend && npm test` | 13 files | 112 |
| Frontend type check | `cd frontend && npx tsc --noEmit` | - | 0 errors |
| Frontend lint | `cd frontend && npm run lint` | - | 0 problems |
| Load test (manual/staging) | `k6 run loadtest/partner-integration.k6.js` | - | not run locally (`k6` unavailable) |

Backend tests run against an in-memory H2 database (`src/test/resources/application.properties`, `MODE=PostgreSQL`), so no PostgreSQL or Docker is needed. The `DatabaseSeeder` still runs, so the demo admin and agent accounts exist during tests. Integration tests use WireMock for the X Bank partner.

CI (`.github/workflows/ci.yml`) runs the backend suite, Lambda module tests, contract fixture validation (`pip install jsonschema` then `python validate_fixtures.py`) and the frontend type-check/lint/tests on every push and pull request.

## Backend

**Unit and configuration tests** (Mockito; configuration tests use a minimal Spring context, no database):

| Suite | Proves |
|---|---|
| `QueryValidatorTest` | Page/size limits, default sort, allow-listed sort fields (SRS 26) |
| `JwtUtilTest` | Token carries identity + role only, never the password; expired, tampered and foreign-key tokens are rejected (SRS 23.3) |
| `ClaimServiceTest` | Every claim status transition, coverage limit, future incident date, ownership (SRS 15, 17.7) |
| `PolicyServiceTest` | Purchase rules, incomplete profile, activation only on full premium, cancel, expiry (SRS 14) |
| `OtpServiceImplTest` | OTP generation, cooldown, expiry, attempt limits, and send-before-store (FR-AUTH) |
| `SmtpOtpSenderTest` | SES SMTP delivery and the `OTP_DELIVERY_FAILED` (503) mapping |
| `SnsOtpSenderTest` | E.164 normalization, the SNS publish payload, and the `OTP_DELIVERY_FAILED` (503) mapping (mocked client, no AWS call) |
| `CompositeOtpSenderTest` | Multi-channel delivery succeeds when at least one channel works and fails only when all do |
| `OtpDeliveryConfigTest` | Channel selection: log only, email only, SMS only, or both |
| `EnvelopeValidatorTest` | Typed envelope parsing, malformed/missing/unknown fields, message-specific header & metadata constants, conditional COMPLETED/FAILED result rules, strict JSON types, Bean Validation on constructed records, unknown type vs unsupported version, contract error body (M1) |
| `PartnerContractFixtureTest` | All 17 M0 contract fixtures pass the Java validator with the expected outcome and error code; error-code catalog matches the schema enum; typed records serialize back into schema-valid envelopes (M1) |
| `IntegrationConfigTest` | Integration beans are absent with the default flag off; `app.integration.partners[]` binding works when enabled; startup validation fails fast on missing partner secret / Lambda credential; `max-request-bytes` binds and normalizes non-positive values; `toString()` never exposes secrets (M2/M12) |
| `IntegrationConfigurationValidatorTest` | Enabled-partner secret requirement, paired key rotation, distinct key ids, safe `http(s)` base URLs without userinfo, unique partner codes, Lambda credential requirement, whitespace secret normalization, no secret leakage (M12) |
| `PartnerRegistryTest` | Case-insensitive trimmed lookup; missing/disabled partner both map to `UNKNOWN_PARTNER`; only active/next secrets resolve; `resolveKey` maps active/next/disabled/blank-secret/ambiguous key ids and hides secrets in `toString`; list all (M2/M3) |
| `PartnerSeederTest` | Insert normalizes fields and stores no secrets; upsert updates the existing row; incomplete definitions and enabled partners without secrets are rejected before any row is saved (M2/M12) |
| `PayloadHashTest` | Raw-bytes and UTF-8 text SHA-256 helpers agree; known vector and null rejection (M3/M4) |
| `PartnerHmacSignerTest` | Sign/verify round trip, fixed string-to-sign vector, malformed/tampered/blank-secret rejection, timestamp formatter (M3) |
| `InMemoryPartnerReplayGuardTest` | Fresh registration, replay rejection, window expiry and re-acceptance, bounded capacity eviction, invalid configuration (M3) |
| `PartnerRequestVerifierTest` | Fixed check order, unknown/missing/disabled keys, signature/timestamp/replay mapping, boundary skew and no secret leakage (M3) |
| `LambdaRequestVerifierTest` | Lambda service credential verification on `/internal/integration/**`: fail-closed when unconfigured, missing/unknown key, signature/skew/replay errors and no secret leakage (M8/M12) |
| `PartnerIdentityVerifierTest` | Company case-insensitive match, wrong/missing company, wrong actor type/id/blank principal -> `IDENTITY_MISMATCH` (M3) |
| `PartnerErrorWriterTest` | Contract JSON body, status/retryable/details, UTC millisecond timestamp, correlation precedence exception -> MDC -> attribute -> header (M3) |
| `CachedBodyHttpServletRequestTest` | Bounded buffering, exact-limit acceptance, declared `Content-Length` rejection before reading, streamed body over-limit rejection, non-positive limits (M12) |
| `CorrelationIdFilterTest` | Reuses/normalizes valid UUID header, replaces malformed/missing with generated UUID, sets MDC/attribute/response header, restores previous MDC on success and failure (M4) |
| `IntegrationStatusTest` | Allowed transitions for every status, terminal set, illegal transition exception carries source/target (M4) |
| `PartnerResilienceTest` | Circuit breaker, bulkhead and retry/backoff behavior (M5) |
| `XBankPartnerClientTest` | Signed outbound call, timeouts, retry/4xx/5xx mapping, circuit open (M5) |
| `XBankMapperTest` | ACL mapping between partner DTOs and internal records (M5) |
| `IntegrationMetricsTest` | Meter names/tags for submit, callback, timeout, recovery and error counters/timers (M11) |
| `IntegrationRecoveryServiceTest` | Retry/replay recovery semantics and retryable status rules (M9) |
| `IntegrationStatusQueryControllerTest` | Status query returns full view with timeline, rejects unknown correlation id, enforces owner/agent/admin read access (M9) |
| `IntegrationAdminControllerTest` | Admin retry creates a new request, rejects non-retryable/unknown statuses, lists dead-lettered/failed/timed-out, replays DLQ messages (M9) |

**Integration tests** (full app + MockMvc over HTTP, exercising security filters, validation and the database together):

| Suite | Proves |
|---|---|
| `AuthAndSecurityIntegrationTest` | Registration always creates a CUSTOMER, 401 vs 403 behaviour, inactive users locked out, passwords never returned (AC-001..006) |
| `PolicyClaimLifecycleIntegrationTest` | Purchase -> pay -> claim -> review -> recommend -> approve end to end, with history; customers cannot touch each other's data (AC-009..021) |
| `ProductPlanIntegrationTest` | Duplicate names, plan validation, deactivation (AC-007, AC-008) |
| `PaginationIntegrationTest` | Defaults, limits, invalid sort/page on all 7 list APIs; server-side keyword and status filters (AC-025..029) |
| `SrsDefectRegressionIntegrationTest` | One test per defect found in the SRS audit (claim-document data leak, profile creation, filters, 500 on missing start date, inactive products, role-before-validation). Keeps them fixed. |
| `PartnerRegistryIntegrationTest` | Boots the real app with `app.integration.enabled=true` and an isolated H2 database: XBANK is seeded pointing at WireMock with per-partner settings, seeding is idempotent, secrets resolve from config, and a disabled partner is rejected with `UNKNOWN_PARTNER` (M2) |
| `PartnerFeatureFlagIntegrationTest` | Default flag off: integration config/security/persistence/correlation/metrics/controllers/sweeper beans and partner chain are absent, entities stay mapped but no partner is seeded, and partner/internal paths fall through to the existing JWT 401 shape with no `X-Correlation-Id` (M3/M4/M11/M12) |
| `PartnerSecurityIntegrationTest` | Full partner chain via MockMvc and a test-only controller: both path prefixes, active/next key rotation, unknown key/signature/skew/replay 401s, envelope 400s, company 403, MDC cleanup, JWT chain isolation (M3) |
| `IntegrationPersistenceIntegrationTest` | Isolated H2 database: JSON payload round trip, full CAS lifecycle with incrementing version/history/`completedAt`, stale CAS `applied=false`, illegal transition and missing request, unique constraints, inbound message dedupe, idempotency replay/conflict semantics (M4) |
| `SubmitClaimSurveyIntegrationTest` | Full-app MockMvc + WireMock against isolated H2: signing, state transitions, retries, idempotency replay, error mapping, validation/identity/role errors (M5) |
| `CallbackIngressIntegrationTest` | Full-app MockMvc through real partner HMAC chain on isolated H2: completed/failed transitions, dedupe, unknown correlation, wrong causation, wrong partner reference, non-awaiting state, unauthenticated (M7) |
| `CallbackTimeoutSweeperTest` | Sweeper transitions stale awaiting requests to TIMED_OUT, does nothing when none are stale (M9) |
| `IntegrationLifecycleIntegrationTest` | End-to-end lifecycle with status timeline, timeout, admin retry/replay and recovery flows (M9/M11) |
| `ObservabilityIntegrationTest` | M11 checks: health is public, metrics are ADMIN-only, integration metrics bean is absent while the feature flag is off, metric names increment after submit/callback/timeout (M11) |
| `RequestHardeningIntegrationTest` | Oversized JWT submit body and oversized signed partner callback are rejected as `PAYLOAD_INVALID` (400) with the documented detail message before buffering/signature processing (M12) |
| `PartnerRolloutIntegrationTest` | With `XBANK_ENABLED=false` the partner is seeded disabled, submit returns 401 `UNKNOWN_PARTNER`, and no request/history/idempotency/message rows are written (M12) |

### Lambda module

`infra/lambda` is a separate Maven module: `mvn -f infra/lambda/pom.xml test` runs `CallbackBridgeHandlerTest` (8 tests) covering valid message processing, invalid signature, missing headers, unknown key id, partial batch failure reporting and MS callback error handling. No AWS account is needed.

### Contract fixtures

```bash
cd docs/contracts/partner-integration
pip install jsonschema
python validate_fixtures.py
```

Validates all 17 fixtures (4 valid, 13 invalid) against the four JSON Schemas, checks every file on disk is in the manifest and checks the expected error taxonomy code.

## Frontend

Vitest + React Testing Library in jsdom. API calls are mocked at the `services/api` boundary, so the tests run without a backend.

| Suite | Proves |
|---|---|
| `lib/pagination.test.ts` | Empty filters are not sent; "Showing x-y of n" maths |
| `lib/integration.test.ts` | Envelope building (UUIDs, actor/role, portal source, idempotency key), status labels/failure flags, terminal statuses and backoff calculation (M10) |
| `components/Pagination.test.tsx` | Previous/Next enable/disable correctly and request the right page |
| `hooks/usePagedList.test.tsx` | Page + filters go to the server; changing a filter returns to page 1 without requesting a stale page |
| `hooks/useIntegrationStatus.test.tsx` | Polls status with exponential backoff, stops on terminal status/unmount, surfaces errors (M10) |
| `services/api.test.ts` | Bearer token on every request; a 401 ends the session and redirects to `/login`; integration API URLs for submit, status, DLQ list, retry and replay |
| `context/AuthContext.test.tsx` | Login/logout persistence; corrupt or unknown-role sessions are discarded |
| `App.test.tsx` | Route guards follow the SRS 13 access matrix for anonymous, customer, agent and admin users, including `/admin/integration/dlq` admin-only guard |
| `components/integration/ClaimSurveyPanel.test.tsx` | Submit form, pending state, status badge/timeline, failure/timeout error states and retry affordance (M10) |
| `pages/shared/ClaimDetail.test.tsx` | Each role sees exactly the claim actions the lifecycle allows; remarks are required and sent; survey panel wiring |
| `pages/admin/Policies.test.tsx` | A real list page: server pagination, server search finds records beyond page 1, cancel refreshes the list |
| `pages/admin/IntegrationDlq.test.tsx` | Admin DLQ list loads entries, retry and replay actions call the API and refresh (M10) |
| `pages/auth/Login.test.tsx` | Login form validation, unverified-account OTP flow and error rendering |

## Pagination design

Lists are paginated on the server: the browser only ever holds one page.

- **Backend:** every list endpoint accepts `page`, `size` (max 100), `sortField`, `sortDir` plus filters, validated by `QueryValidator`. Policies, claims and payments also accept `keyword`.
- **Frontend:** `usePagedList` (`src/hooks`) wraps React Query, keeps the previous page on screen while the next loads, and resets to page 1 when a filter changes. `Pagination` (`src/components`) renders the footer. Search boxes are debounced (`useDebouncedValue`) so typing sends one request.
- **Pickers** (choose a customer/policy in a form) search the server and show the top 20 matches instead of loading every record.

## Partner integration testing notes

- **Feature flag:** default tests run with `app.integration.enabled=false`; integration suites opt in with explicit properties and `XBANK_ACTIVE_KEY_SECRET`. The test `application.properties` exposes `XBANK_ENABLED` for the rollout test.
- **Secrets:** test secrets are dummy values in test sources only; production secrets come from environment variables and are masked in `toString()`.
- **Load test:** `loadtest/partner-integration.k6.js` is syntax-checked only because `k6` is not installed in this environment and no live AWS/partner stack exists. See `loadtest/README.md`.
- **Security:** controls and residual risks (including the in-memory replay guard per replica) are documented in `docs/security/PARTNER_INTEGRATION_SECURITY_REVIEW.md`.
