# ADR-0007: Hosting and module boundary

- **Status:** Accepted
- **Date:** 2026-12-30
- **Modules:** M0 (contract), applies to all

## Context

The existing app is a modular monolith (one Spring Boot backend, one React SPA,
PostgreSQL). The new flow adds a partner-facing integration, an SQS queue with
a DLQ, and a Lambda. We need to decide where each piece lives so the existing
domain modules stay untouched and the parts can later be extracted.

## Decision

**Backend: one new package inside the monolith**,
`com.insurance.insurancemgmt.integration`, with clear sub-boundaries:

```
integration/
  envelope/       envelope records, message types, validation, error codes, payload hash (M1)
  config/         partner registry, key resolution & properties (M2/M3)
  security/       partner security chain, HMAC verifier, replay guard, identity checks (M3)
  persistence/    entities, repositories, CAS state machine, idempotency, correlation filter config (M4)
  web/            correlation MDC filter (M4); UI-facing submit/status controllers (M5/M7/M9)
  client/         PartnerClient + X Bank adapter + mapper (M5)
  callback/       internal callback endpoint called by Lambda (M7)
  lifecycle/      timeout sweeper, replay scheduling (M9)
  messaging/      queue abstractions & local harness config (M6)
```

- Existing domain modules (`claim`, `policy`, …) are not modified to know about
  partners. When a result must affect a claim (M9), the integration service
  calls an existing service interface or publishes an in-process domain event.
- Partner DTOs live only under `integration/client/xbank/dto`; the
  anti-corruption layer maps them to internal types.
- Disabled by default: `app.integration.enabled=false`, same pattern as
  `app.otp.sms.enabled`. With it off, no integration configuration, validator,
  registry, seeder, security filter chain, partner filter, persistence service,
  correlation filter, endpoint or scheduler bean is active, so tests and local
  runs without AWS behave exactly as today. JPA entities and Spring Data
  repositories remain mapped/registered because they are scanned normally; no
  integration table is read or written and no partner is seeded/called.
- Implemented boundaries (M1–M4): `envelope/`, `config/`, `security/`,
  `persistence/` and the correlation filter in `web/`. `PartnerSecurityConfig`
  owns the ordered partner chain and constructs its filters inside the chain
  (not as `Filter` beans) to prevent Boot auto-registration globally.
  `IntegrationPersistenceConfig` registers the correlation filter through a
  `FilterRegistrationBean` only under the same flag. Integration JSON columns
  use Hibernate `@JdbcTypeCode(SqlTypes.JSON)`; no new Maven dependency was
  added for M1–M4. Outbound client, controllers, callback, queue and Lambda
  packages remain M5–M9 work.

**Lambda: a separate deployable in the same repo**, `infra/lambda/callback-bridge/`
(Java 21, same toolchain as the backend; M8). It:

- consumes `partner-callbacks` via an event source mapping (ADR-0005);
- verifies partner signature and envelope structure (shared contract, duplicated
  minimal code — the Lambda has no dependency on the backend jar);
- calls MS `POST /internal/integration/callbacks` over HTTPS with a signed
  Lambda service credential;
- has **no database access**, no partner credentials and no business logic.

**Infrastructure as code:** `infra/` holds queue, DLQ, IAM, event source mapping
and alarm definitions (M6/M8/M11). Local dev uses ElasticMQ/LocalStack; a real
AWS account is not needed for M0–M5.

**Not a separate microservice yet.** The integration package is designed with
the same seams the existing future-scope doc describes (DTO boundaries,
service interfaces, stable IDs), so it can be extracted into an
`integration-service` later if traffic or team ownership demands it.

## Rejected alternatives

- **Separate integration microservice now.** Adds deployment, networking,
  auth and observability work before a single partner flow is proven.
- **Partner logic inside `ClaimServiceImpl`.** Couples claim lifecycle to one
  bank's schema and makes the anti-corruption layer impossible.
- **Lambda reading/writing PostgreSQL directly.** Splits business invariants
  across two codebases and bypasses MS validation.
- **Putting everything in a new repo.** Contracts, CI and review would be
  split before there is a team boundary to justify it.

## Consequences

- New package is additive; existing tests stay green with the feature disabled.
- Extraction later is a package move plus an HTTP client, not a rewrite.
- Lambda/Java build is separate from the Maven backend build (its own small
  module or standalone project under `infra/`).
