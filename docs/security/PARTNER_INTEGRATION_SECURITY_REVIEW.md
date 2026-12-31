# Partner Integration Security Review (M12)

| Field | Value |
|---|---|
| Scope | X Bank motor-survey integration (M0–M12) |
| Review type | Internal design and implementation review (self-assessment) |
| Date | 2026-12-31 |
| Status | Controls implemented and covered by automated tests; independent penetration test and production AWS review outstanding |
| Related | `docs/architecture/PARTNER_INTEGRATION.md`, ADR-0003, ADR-0005, ADR-0006, `docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md` |

## 1. Scope

In scope:

- Inbound partner callback chain (`/api/partner/**`) and the Lambda bridge
  callback chain (`/internal/integration/**`).
- User-facing submit (`POST /api/integration/claim-surveys`) and status query
  (`GET /api/integration/requests/{correlationId}`) endpoints.
- Admin recovery and DLQ endpoints (`/api/admin/integration/**`).
- Configuration, secrets, startup validation, request-size limits, logging,
  metrics, and the Lambda callback bridge (`infra/lambda`).
- IAM/SQS/SNS/Lambda wiring in `infra/terraform`.

Out of scope:

- The existing non-integration JWT auth, OTP, policy, payment, and claim flows
  (covered by their own tests and the SRS compliance audit).
- Real X Bank infrastructure, production AWS account, or live PostgreSQL.
- Frontend hardening beyond the integration UI (the SPA uses the same JWT and
  API client as the rest of the application).

## 2. Assets and trust boundaries

| Asset | Sensitivity | Where it lives |
|---|---|---|
| Partner HMAC secrets (`XBANK_ACTIVE_KEY_SECRET`, `XBANK_NEXT_KEY_SECRET`) | Critical | Environment variables only; never in the `partner` table or logs |
| Lambda service credential (`LAMBDA_SERVICE_KEY_ID/SECRET`) | Critical | Environment on backend and Lambda; never logged |
| JWT signing secret | Critical | Environment (`JWT_SECRET`); existing configuration |
| Integration request payloads (claim, vehicle, contact data) | Confidential (PII) | `integration_request.request_payload` JSONB/JSON, masked in logs |
| Idempotency keys and response snapshots | Internal | `idempotency_key` table |
| Partner callbacks and SQS queue messages | Confidential | `partner-callbacks` SQS queue, Lambda, backend |
| Admin recovery actions and DLQ view | Internal | Admin-only REST + UI |

Trust boundaries:

1. Internet → backend JWT endpoints (users).
2. Internet/X Bank → backend HMAC partner endpoints (`/api/partner/**`).
3. SQS → Lambda → backend service-credential endpoint (`/internal/integration/**`).
4. Backend → X Bank outbound API (signed outbound requests).
5. Operators/CI → environment variables and Terraform state.

## 3. Threat model and controls

| # | Threat | Vector | Implemented control | Evidence |
|---|---|---|---|---|
| T1 | Forged partner callback | Unsigned or tampered HTTP request to `/api/partner/**` | HMAC-SHA256 over `timestamp + "\n" + sha256Hex(body)` with constant-time comparison; unknown key → `UNKNOWN_PARTNER`, bad signature → `SIGNATURE_INVALID` | `PartnerHmacSigner`, `PartnerRequestVerifier`, `PartnerRequestVerifierTest`, `PartnerSecurityIntegrationTest`, `PartnerHmacSignerTest` |
| T2 | Replayed callback | Re-sending a captured signed request | 300 s timestamp window and in-memory replay guard keyed by key id + signature, TTL = window + 1 s; replay → `REPLAY_DETECTED` | `InMemoryPartnerReplayGuard`, `InMemoryPartnerReplayGuardTest`, `PartnerRequestVerifierTest` |
| T3 | Identity/tenant confusion | Partner sends envelope whose `metadata.company`, actor, or target does not match the signing partner/user | Envelope structure validation, company match, actor match on submit, `IDENTITY_MISMATCH` (403) | `PartnerIdentityVerifier`, `PartnerEnvelopeFilter`, `PartnerIdentityVerifierTest`, `PartnerSecurityIntegrationTest`, `SubmitClaimSurveyIntegrationTest` |
| T4 | Lambda endpoint abuse | Direct call to `/internal/integration/**` without going through SQS/Lambda | Separate Lambda service credential (`X-Lambda-Key-Id/Timestamp/Signature`), fail-closed if unconfigured, same timestamp/skew/replay rules, plus partner signature still required | `LambdaRequestVerifier`, `LambdaRequestVerifierTest`, `PartnerAuthenticationFilter` |
| T5 | SQS/Lambda tampering | Message injected or modified in the queue | Lambda verifies partner HMAC from SQS message attributes before calling MS, re-signs with fresh timestamp, rejects unknown key ids and missing attributes, returns partial batch failures | `CallbackBridgeHandler`, `CallbackBridgeHandlerTest`, `infra/terraform/messaging.tf` |
| T6 | Replay after SQS delay | Original signature expires while queued | Lambda re-signs with a fresh timestamp when bridging to MS; original signature is verified against the preserved body | `CallbackBridgeHandlerTest` |
| T7 | Oversized request / memory exhaustion | Large POST to submit or partner endpoints | Bounded body read (`maxRequestBytes`, default 65,536 bytes) rejects declared `Content-Length` or streamed body over the limit before buffering; maps to `PAYLOAD_INVALID` (400) | `CachedBodyHttpServletRequest`, `RequestBodyTooLargeException`, `IntegrationSubmitController`, `PartnerAuthenticationFilter`, `CachedBodyHttpServletRequestTest`, `RequestHardeningIntegrationTest` |
| T8 | Misconfigured deployment silently failing open | Missing partner secret, partial key rotation, bad base URL, missing Lambda credential, duplicate partners | Fail-fast startup validation (`IntegrationStartupValidator` + `IntegrationConfigurationValidator`) before seeding; errors name the property but never print secret values | `IntegrationConfigurationValidatorTest`, `IntegrationConfigTest`, `PartnerSeederTest` |
| T9 | Secret leakage | Config `toString()`, logs, DB rows, error messages | `toString()` masks active/next keys and Lambda secret; secrets are never seeded into `partner`; verifier errors do not echo secrets; startup errors omit values; logs use correlation ids/status codes | `IntegrationProperties`, `PartnerDefinition`, `PartnerRegistryTest`, `IntegrationConfigurationValidatorTest`, `IntegrationConfigTest` |
| T10 | Idempotency abuse / duplicate processing | Same key with changed payload, or duplicate callbacks | Idempotency table with payload hash; same key + same payload replays stored outcome, same key + different payload → `DUPLICATE_REQUEST` (409); inbound message dedupe on message id; callback state-machine CAS | `IdempotencyService`, `IntegrationPersistenceIntegrationTest`, `SubmitClaimSurveyIntegrationTest`, `CallbackIngressIntegrationTest` |
| T11 | Unauthorized admin recovery / DLQ access | Non-admin invokes retry/replay/DLQ or reads another user's status | `/api/admin/**` and `/api/integration/**` role guards; `@PreAuthorize` on admin controller; status query allows ADMIN/AGENT or the owning CUSTOMER only | `SecurityConfig`, `IntegrationAdminController`, `IntegrationStatusQueryController`, `IntegrationAdminControllerTest`, `IntegrationStatusQueryControllerTest`, frontend `App.test.tsx` |
| T12 | Unauthorized submit | Anonymous or wrong-role user submits a survey | JWT required; `hasAnyRole('ADMIN','AGENT','CUSTOMER')`; envelope actor must equal the authenticated principal id/role | `SecurityConfig`, `IntegrationSubmitController`, `SubmitClaimSurveyIntegrationTest` |
| T13 | Metrics/actuator exposure | Public scrape of sensitive metrics | Only `/actuator/health` is public; all other actuator endpoints (`metrics`, `prometheus`, `info`) require ADMIN role; integration metrics bean absent when flag off | `SecurityConfig`, `ObservabilityIntegrationTest`, `application.properties` |
| T14 | Feature-flag rollout risk | Enabling integration in an unintended environment or partner | Global `app.integration.enabled` defaults false and gates all integration beans/controllers/filters/schedulers/metrics; per-partner `enabled` flag makes a disabled partner behave as `UNKNOWN_PARTNER` with no outbound call | `PartnerFeatureFlagIntegrationTest`, `PartnerRolloutIntegrationTest` |
| T15 | Correlation/audit gaps | Missing correlation id across logs, error bodies, headers | `CorrelationIdFilter` accepts/reuses valid UUIDs, generates otherwise, populates MDC/attribute/response header, cleans up on error; all integration errors include `correlationId` | `CorrelationIdFilterTest`, `PartnerErrorWriterTest` |
| T16 | Outbound partner outage / retry storm | Partner down, slow, or flaky | Circuit breaker, bounded retries with exponential backoff, bulkhead, connection/read timeouts, failure taxonomy; no transaction held across HTTP call | `PartnerResilienceTest`, `XBankPartnerClientTest`, `SubmitClaimSurveyIntegrationTest` |
| T17 | Lost/failed callbacks | Lambda or callback processing failure | SQS DLQ + CloudWatch alarms, timeout sweeper (`TIMED_OUT`), admin retry/replay, runbook | `infra/terraform/monitoring.tf`, `infra/terraform/messaging.tf`, `CallbackTimeoutSweeperTest`, `IntegrationAdminControllerTest`, `docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md` |
| T18 | PII in logs | Debug logging of payloads | Logs emit correlation id, partner code, status, error code, duration; payload bodies are not logged by integration services (request bodies stored in DB for audit) | Integration service logging statements reviewed (`SubmitClaimSurveyService`, `CallbackIngressService`, `IntegrationRecoveryService`) |

## 4. Control detail

### 4.1 Partner authentication and trust layer

- `PartnerSecurityConfig` creates a dedicated `SecurityFilterChain` ordered
  first, matched only to `/api/partner/**` and `/internal/integration/**`, with
  the JWT chain kept separate.
- `PartnerAuthenticationFilter`:
  - buffers the body within `maxRequestBytes` (M12; default 64 KiB) and rejects
    oversized bodies as `PAYLOAD_INVALID` (400) before signature processing;
  - dispatches `/internal/integration/**` through `LambdaRequestVerifier`
    (Lambda service credential) and `/api/partner/**` through
    `PartnerRequestVerifier` (partner HMAC key);
  - records `PartnerPrincipal` / `LambdaPrincipal` in the security context and
    exposes the cached body to downstream filters/controllers.
- `PartnerEnvelopeFilter` validates the envelope structure and rejects
  identity mismatches before controllers run.
- Error bodies follow the `error-response.v1` contract and never include
  secrets.

### 4.2 Secrets and configuration

- Partner secrets are supplied only via environment variables
  (`XBANK_ACTIVE_KEY_SECRET`, `XBANK_NEXT_KEY_SECRET`, optional
  `XBANK_NEXT_KEY_ID`) and resolved by `PartnerRegistry` at request time.
- `IntegrationProperties.PartnerDefinition` and `.Lambda` mask secret fields in
  `toString()`; `IntegrationConfigurationValidator` error messages never include
  secret values.
- `IntegrationConfigurationValidator` enforces (when integration is enabled):
  non-blank `code`, `name`, `baseUrl` (absolute `http`/`https` with host and no
  userinfo), `activeKeyId`; `activeKeySecret` for enabled partners; paired
  `nextKeyId`/`nextKeySecret`; `nextKeyId` distinct from `activeKeyId`; unique
  partner codes (case-insensitive); and Lambda `key-id` + `secret`.
- `PartnerSeeder` validates all partner definitions before saving any row.

### 4.3 Lambda callback bridge

- `CallbackBridgeHandler` (in `infra/lambda`) reads `partner-callbacks` SQS
  messages, verifies `X-Partner-*` HMAC attributes against the configured
  partner active key, re-signs the raw body with a fresh timestamp, and posts to
  MS with `X-Lambda-*` service credential headers.
- Returns `SQSBatchResponse` partial failures so only failed messages retry and
  eventually reach the SQS DLQ.
- Terraform wires the Lambda IAM role with least-privilege SQS/SNS permissions;
  the queue and DLQ use server-side encryption and retention settings, with
  CloudWatch alarms for DLQ depth and callback errors (M11).

### 4.4 Request hardening and rollout

- Global request-size bound `app.integration.max-request-bytes`
  (`INTEGRATION_MAX_REQUEST_BYTES`, default 65536) enforced on the JWT submit
  endpoint and the partner/Lambda filter chain.
- Per-partner `enabled` flag seeded from `XBANK_ENABLED` (default true in config;
  global flag still defaults false). Disabled partner → `UNKNOWN_PARTNER` (401)
  with no rows written and no outbound call.

## 5. Residual risks and recommendations

| Risk | Current state | Recommendation before production |
|---|---|---|
| Replay guard is in-memory per replica | Blocks replays on a single instance; a retry landing on another replica could pass | Use a shared store (Redis/PostgreSQL unique key with TTL) or sticky routing + single writer for partner callbacks |
| No API gateway rate limiting / WAF | Backend has bounded body size and bulkhead but no per-IP/per-key rate limit | Add gateway/LB rate limits and WAF rules; alert on 401 bursts |
| TLS termination not in this repo | Assumed at load balancer | Enforce HTTPS-only listener, TLS 1.2+, HSTS at the edge; keep partner `baseUrl` on https in deployed environments |
| Secrets in environment variables | Acceptable for local/staging; masked in logs | Move to AWS Secrets Manager / SSM SecureString injected at deploy time; rotate active/next keys per runbook |
| `spring.jpa.hibernate.ddl-auto=update` | Convenient for demo/test | Use Flyway/Liquibase migrations in production and set `ddl-auto=validate` |
| PostgreSQL-only verification incomplete | Tests run on H2 `MODE=PostgreSQL`; no live PostgreSQL in CI | Run integration tests against a PostgreSQL service container in CI/staging |
| Load test not run locally / not in CI | k6 script syntax-checked only; `k6` unavailable in this environment | Execute against staging with stubbed partner and record baseline; optionally add a scheduled k6 job |
| Terraform not validated locally | `terraform` binary unavailable in this environment | Run `terraform fmt -check`/`validate`/`plan` in CI with a remote backend |
| No independent security test | Internal review + automated tests only | Commission penetration test / threat-model workshop before go-live |
| Contact PII stored in integration payload | Needed for partner flow and audit | Confirm retention policy, restrict DB access, consider column encryption/masking |

## 6. Verification and test evidence

Automated coverage relevant to this review (see `docs/TESTING.md` for the full
suite):

- Backend unit/contract: `EnvelopeValidatorTest`, `PartnerContractFixtureTest`,
  `PayloadHashTest`, `PartnerHmacSignerTest`, `InMemoryPartnerReplayGuardTest`,
  `PartnerRequestVerifierTest`, `LambdaRequestVerifierTest`,
  `PartnerIdentityVerifierTest`, `PartnerErrorWriterTest`,
  `CorrelationIdFilterTest`, `IntegrationConfigurationValidatorTest`,
  `CachedBodyHttpServletRequestTest`, `PartnerRegistryTest`, `PartnerSeederTest`,
  `IntegrationConfigTest`.
- Backend integration: `PartnerSecurityIntegrationTest`,
  `PartnerFeatureFlagIntegrationTest`, `PartnerRegistryIntegrationTest`,
  `IntegrationPersistenceIntegrationTest`, `SubmitClaimSurveyIntegrationTest`,
  `CallbackIngressIntegrationTest`, `CallbackTimeoutSweeperTest`,
  `IntegrationAdminControllerTest`, `IntegrationStatusQueryControllerTest`,
  `IntegrationLifecycleIntegrationTest`, `IntegrationRecoveryServiceTest`,
  `IntegrationMetricsTest`, `ObservabilityIntegrationTest`,
  `RequestHardeningIntegrationTest`, `PartnerRolloutIntegrationTest`,
  `AuthAndSecurityIntegrationTest`.
- Lambda: `CallbackBridgeHandlerTest`.
- Contract fixtures: `python validate_fixtures.py` (17 fixtures, 0 failures).
- Frontend: `services/api.test.ts` (endpoint wiring) and `App.test.tsx`
  (role guards including `/admin/integration/dlq`).
- CI: `.github/workflows/ci.yml` runs backend, Lambda, contract fixture, and
  frontend checks on push/PR.

Manual/ops evidence still required before go-live:

- Staging run of `loadtest/partner-integration.k6.js` against a WireMock/stub
  partner.
- AWS deployment check: SQS encryption, DLQ redrive, Lambda env vars (no
  secrets in plaintext code), CloudWatch alarm notifications, Secrets Manager
  wiring.
- Verified `INTEGRATION_ENABLED=false` default in production configuration and
  intentional rollout per-partner via `XBANK_ENABLED`.

## 7. Sign-off checklist

- [ ] Product/engineering owner confirms threat model and residual risks.
- [ ] Security reviewer signs off independent of implementation author.
- [ ] Staging load test executed and thresholds met.
- [ ] Secrets moved to managed secret store and rotation drill completed.
- [ ] PostgreSQL-backed integration test run recorded.
- [ ] Production HTTPS/rate-limit/WAF controls verified.
- [ ] Rollout plan (flag off → partner disabled → canary enabled → full)
      agreed with operations.
