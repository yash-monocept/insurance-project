# Partner Integration — Contract & Roadmap

**Status:** M0-M12 complete. The v1 contract (schemas, fixtures, ADRs), the
envelope/validation core, partner registry/config, HMAC/Lambda auth trust
chain, persistence/correlation layer, outbound partner client and submit
endpoint, queue infrastructure, callback ingress, Lambda callback bridge, async
lifecycle/recovery, status UI, observability and hardening are implemented in
the monolith. Everything is behind `app.integration.enabled=false` by default:
integration configuration, security and persistence service beans, controllers,
the partner security chain, the correlation filter, metrics, the timeout
sweeper and partner seeding are absent/disabled; JPA entities and Spring Data
repositories remain mapped/registered but no partner or integration row is read
or written, no partner row is seeded and no partner is called.

**Audience:** the insurance backend team, the X Bank / motor partner integration
team, and reviewers of the codebase.

**Companion files**

- ADRs: [`adr/`](adr/README.md)
- Machine-readable schemas, fixtures and validation tooling:
  [`../contracts/partner-integration/`](../contracts/partner-integration/)
- Background: [`SYSTEM_ARCHITECTURE.md`](SYSTEM_ARCHITECTURE.md),
  [`../future-scope/FUTURE_MICROSERVICES_INTEGRATION.md`](../future-scope/FUTURE_MICROSERVICES_INTEGRATION.md)

---

## 1. What we are building

A partner integration where a user request inside the Insurance app triggers a
partner call (reference flow: a motor claim survey request to X Bank), the
partner accepts it and answers **asynchronously** through a queue, and the
insurance system applies the result safely.

```
Customer / Agent UI
        │  POST /api/integration/claim-surveys   (JWT + envelope)
        ▼
Insurance MS (Spring Boot modular monolith)
        │  1. authenticate (existing JWT)
        │  2. validate envelope + payload (JSON Schema / Bean Validation)
        │  3. persist integration_request (correlationId, status=RECEIVED)
        │  4. POST signed envelope to partner (short timeout, idempotencyKey)
        │◄───────── 202 { partnerReference } ─────────► X Bank / car client
        │  5. status=AWAITING_CALLBACK, return 202 to UI
        │
        │                                  6. async result envelope
        │                                         │  (signed, SQS message attributes)
        │                                         ▼
        │                              AWS SQS  partner-callbacks
        │                                         │  failure ×3
        │                                         ▼
        │                              AWS SQS  partner-callbacks-dlq
        │
        │  9. apply result (CAS state transition)      7. poll (batch, partial failure)
        │◄──────────────── Lambda callback-bridge ◄────┘
        │   POST /internal/integration/callbacks (signed service call)
        │
        ▼  8. dedupe (idempotency key), persist raw message, CALLBACK_RECEIVED → APPLIED → COMPLETED
   PostgreSQL (integration_request, integration_message, idempotency_key, status history)

UI  ──►  GET /api/integration/requests/{correlationId}  (poll status)
```

### Mapping to the original sketch

| Sketch element | Contract decision |
|---|---|
| `UI request == client`, "1. request validation / 2. valid request body / 3. Auth" | UI → MS uses the existing JWT auth and the shared envelope; validation is structural + semantic + trust (Section 5). |
| `MS → X Bank/car client`, "put request" | Synchronous signed submit returning `202` + `partnerReference` (ADR-0004). |
| `X Bank/car client → AWS SQS/DLQ`, "Async" | Partner writes the result envelope directly to the callback queue (cross-account `SendMessage`). |
| `Lambda ↔ SQS`, "pull request" | Lambda event source mapping; batch 10, partial batch failure, DLQ after 3 receives (ADR-0005). |
| `Lambda → MS`, "request:1" | Lambda calls MS's internal callback endpoint with a service credential. |
| `SQS: 1` | One callback queue + one DLQ (Section 7). |
| `header{}` / `request.metadata{source, corecationid}` / `payload{}` / `company: user` | Envelope in Section 3. `corecationid` is corrected to `correlationId`; `company` and `actor` are audit assertions only, never authority. |

---

## 2. Concepts, in one paragraph each

- **Envelope.** A fixed outer structure (`header` + `request.metadata` +
  `request.payload`) shared by every message type, so protocol concerns
  (identity, correlation, versioning) are handled once and payloads can evolve
  independently.
- **Correlation ID.** One UUID for a business transaction, copied unchanged
  through UI → MS → partner → SQS → Lambda → MS. It is what support searches on
  and what every log line and DB row carries. Distinct from `messageId` (one
  per message), `causationId` (the message that caused this one) and
  `idempotencyKey` (protects one business effect). See ADR-0002.
- **Async request–reply.** The caller gets an immediate acknowledgement (`202`
  + reference) and the business result arrives later on another channel.
  Prevents long HTTP calls, lets the UI stay responsive, and lets the result
  survive the server being down.
- **At-least-once delivery.** SQS may deliver the same message more than once.
  Consumers must make duplicate processing harmless instead of assuming
  "exactly once".
- **Idempotency.** The same request applied twice has the same effect as once.
  Implemented with a unique `(partner_code, idempotency_key)` row and stored
  response snapshot; same key + same payload returns the stored response, same
  key + different payload returns `409 DUPLICATE_REQUEST`.
- **Transactional outbox.** Write business data and "message to publish" in one
  DB transaction, then a relay publishes. **Not needed in v1** because the
  partner writes to the queue directly (ADR-0004); it returns if MS ever becomes
  a queue producer.
- **DLQ (dead-letter queue).** A parking queue for messages that keep failing.
  Max receive count 3, alarm on depth ≥ 1, retention 14 days, replay only
  manually after a fix. Without an alarm and a replay path a DLQ is a
  graveyard.
- **Visibility timeout.** How long a received message is hidden from other
  consumers. Must exceed the consumer's maximum processing time (60s > 30s
  Lambda timeout) or the same message is processed twice concurrently.
- **Partial batch failure.** Lambda reports exactly which messages in a batch
  failed (`ReportBatchItemFailures`); SQS retries only those instead of the
  whole batch.
- **State machine.** The explicit set of integration statuses and allowed
  transitions, enforced with compare-and-set updates so concurrent or duplicate
  callbacks cannot apply a business effect twice (ADR-0006).
- **Anti-corruption layer (ACL).** Partner DTOs stay in their own package and
  are mapped to internal types; a change in X Bank's schema cannot leak into
  `Claim`/`Policy`.
- **HMAC request signing.** Shared-secret signature over the timestamp and the
  raw body bytes; proves origin, integrity and freshness without a session.
- **Circuit breaker / bulkhead.** Stop calling a failing partner and isolate
  its threads so one partner cannot exhaust MS resources.
- **Schema versioning.** `MAJOR.MINOR`, additive within a major; breaking
  changes need a new major supported in parallel.
- **Lambda event source mapping.** AWS polls SQS and invokes Lambda; Lambda
  does not poll the queue itself.

---

## 3. Envelope contract (v1.0)

Schema: [`schemas/envelope.v1.schema.json`](../contracts/partner-integration/schemas/envelope.v1.schema.json)

### 3.1 Header (transport, identical for all message types)

| Field | Type | Required | Rules | Notes |
|---|---|---|---|---|
| `messageId` | string (UUID) | yes | UUID v1–v8, lowercase hex | new per message, including retries |
| `correlationId` | string (UUID) | yes | UUID | same for the whole business transaction |
| `causationId` | string (UUID) or null | no | UUID | `messageId` of the message that caused this one; result callback points at the request `messageId` |
| `messageType` | string | yes | `^[A-Z][A-Z0-9_]*(\.[A-Z0-9_]+)+$` | e.g. `CLAIM.SURVEY.REQUEST`, `CLAIM.SURVEY.RESULT` |
| `schemaVersion` | string | yes | `^\d+\.\d+$` | v1 messages use `1.0` |
| `timestamp` | string (UTC) | yes | `YYYY-MM-DDTHH:MM:SS(.sss)?Z` | signing time; ±300s accepted (ADR-0003) |
| `source` | string | yes | `^[A-Z][A-Z0-9_]{1,39}$` | **sending system**: `INSURANCE_MS`, `XBANK`, `LAMBDA_BRIDGE` |
| `target` | string | yes | same as source | receiving system / partner code |
| `idempotencyKey` | string | yes | 8–128 chars, `[A-Za-z0-9._:-]` | stable across retries of one business effect |

### 3.2 `request.metadata` (business context)

| Field | Type | Required | Rules | Notes |
|---|---|---|---|---|
| `source` | string | yes | 1–60 chars | **originating channel**: `CUSTOMER_PORTAL`, `AGENT_PORTAL`, `ADMIN_PORTAL`, `XBANK_CALLBACK` |
| `company` | string | yes | `^[A-Z0-9_]{2,40}$` | partner/tenant code; must match the authenticated partner |
| `actor.type` | enum | yes | `USER`, `SERVICE` | |
| `actor.id` | string | yes | 1–100 chars | user id or service id (`XBANK:CALLBACK`, `LAMBDA_BRIDGE`) |
| `actor.role` | string | no | ≤ 40 chars | `CUSTOMER`, `AGENT`, `ADMIN`, `PARTNER` |

### 3.3 `request.payload`

Message-type specific; constrained by the message schema. Amounts are decimal
strings with an ISO-4217 currency (never floating point):

```json
{ "amount": "85000.00", "currency": "INR" }
```

### 3.4 Worked example — `CLAIM.SURVEY.REQUEST` (MS → partner)

```json
{
  "header": {
    "messageId": "1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8",
    "correlationId": "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d",
    "causationId": null,
    "messageType": "CLAIM.SURVEY.REQUEST",
    "schemaVersion": "1.0",
    "timestamp": "2026-12-30T10:15:30Z",
    "source": "INSURANCE_MS",
    "target": "XBANK",
    "idempotencyKey": "survey-req:CLM-2026-000123:1"
  },
  "request": {
    "metadata": {
      "source": "CUSTOMER_PORTAL",
      "company": "XBANK",
      "actor": { "type": "USER", "id": "CUST-42", "role": "CUSTOMER" }
    },
    "payload": {
      "claimNumber": "CLM-2026-000123",
      "policyNumber": "POL-2026-000456",
      "incidentDate": "2026-12-01",
      "surveyType": "MOTOR_DAMAGE_ASSESSMENT",
      "vehicle": {
        "registrationNumber": "KA01AB1234",
        "make": "Maruti",
        "model": "Swift",
        "manufactureYear": 2022
      },
      "incidentLocation": { "city": "Bengaluru", "state": "KA" },
      "claimAmount": { "amount": "85000.00", "currency": "INR" },
      "contact": {
        "name": "Asha Rao",
        "mobile": "9876543210",
        "email": "asha@example.com"
      }
    }
  }
}
```

The partner replies to the submit with `202 Accepted` and
`{ "partnerReference": "XB-SURV-7781" }`.

### 3.5 Worked example — `CLAIM.SURVEY.RESULT` (partner → SQS → Lambda → MS)

```json
{
  "header": {
    "messageId": "2c3d4e5f-6071-4b82-9c93-a4b5c6d7e8f9",
    "correlationId": "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d",
    "causationId": "1b2c3d4e-5f60-4a71-8b82-93a4b5c6d7e8",
    "messageType": "CLAIM.SURVEY.RESULT",
    "schemaVersion": "1.0",
    "timestamp": "2026-12-30T11:02:10Z",
    "source": "XBANK",
    "target": "INSURANCE_MS",
    "idempotencyKey": "xbank:survey-result:XB-SURV-7781"
  },
  "request": {
    "metadata": {
      "source": "XBANK_CALLBACK",
      "company": "XBANK",
      "actor": { "type": "SERVICE", "id": "XBANK:CALLBACK", "role": "PARTNER" }
    },
    "payload": {
      "claimNumber": "CLM-2026-000123",
      "partnerReference": "XB-SURV-7781",
      "surveyStatus": "COMPLETED",
      "surveyedAt": "2026-12-30T10:55:00Z",
      "surveyor": {
        "name": "R. Menon",
        "registrationNumber": "SURV-KA-2211"
      },
      "assessment": {
        "repairable": true,
        "totalLoss": false,
        "estimatedRepairCost": { "amount": "62000.00", "currency": "INR" },
        "recommendation": "PARTIAL"
      },
      "remarks": "Front bumper and bonnet damage; paint and labour included."
    }
  }
}
```

`surveyStatus` is `COMPLETED` or `FAILED`; when `FAILED`, `assessment` is
omitted and `failureReason` is required. `recommendation` is `APPROVE`,
`PARTIAL`, `REJECT` or `REFER`.

> **Reference profile notice.** The business payload above is an illustrative
> "motor claim survey" profile chosen to make the contract testable end to end
> before the real X Bank field list arrives. The envelope, IDs, errors and state
> machine are the stable part; payload field names will be reconciled with the
> partner's specification and only the payload schema/fixtures change.

---

## 4. Identity, authentication and authorization

Full reasoning in [ADR-0003](adr/0003-partner-authentication-and-identity.md).

| Hop | Trust mechanism |
|---|---|
| UI → MS | existing JWT + role rules (`CUSTOMER` owner, `AGENT`, `ADMIN`) |
| MS → partner submit | HMAC-SHA256 headers `X-Partner-Key-Id`, `X-Partner-Timestamp`, `X-Partner-Signature` |
| Partner → SQS | cross-account SQS queue policy scoped to the partner's AWS principal (`sqs:SendMessage` only) |
| SQS → Lambda | SQS message attributes `keyId`, `timestamp`, `signature`; Lambda verifies partner signature |
| Lambda → MS callback | Lambda service credential (signed request / OAuth2 client credentials) + verified partner identity attribute |
| MS → PostgreSQL | existing datasource credentials |

Signature string-to-sign:

```
stringToSign = timestamp + "\n" + lowercaseHex(SHA_256(rawBodyBytes))
signature    = "v1=" + lowercaseHex(HMAC_SHA256(partnerSecret, stringToSign))
```

Signing uses the raw body bytes exactly as sent. Timestamps outside ±300s are
rejected (`TIMESTAMP_SKEW`). Signatures are not inside the JSON body
(ADR-0001).

Identity rules:

- The partner is derived from the authenticated key/principal. The body's
  `request.metadata.company` must equal that partner code, otherwise
  `IDENTITY_MISMATCH`.
- For UI-originated requests the actor comes from the JWT; for callbacks it is
  the partner service actor. The JSON body is never the source of authority.

**Implemented in M3** (`com.insurance.insurancemgmt.integration.security`):

- `PartnerSecurityConfig` registers a stateless `SecurityFilterChain` ordered
  `@Order(1)` for `/api/partner/**` and `/internal/integration/**`, requiring
  `ROLE_PARTNER`; the existing JWT chain is untouched. The partner filters are
  constructed inside the chain (not exposed as `Filter` beans) so Boot does not
  auto-register them globally.
- `PartnerAuthenticationFilter` buffers the exact raw body in
  `CachedBodyHttpServletRequest`, calls `PartnerRequestVerifier`, records the
  authenticated `PartnerPrincipal` in the security context/request attribute
  and continues with a replayable body.
- `PartnerRequestVerifier` checks in order: key id → enabled partner/configured
  secret (`PartnerRegistry.resolveKey`), HMAC-SHA256 (`PartnerHmacSigner`),
  timestamp parse and ±300s window, replay (`ReplayGuard`,
  `InMemoryPartnerReplayGuard`). Failure mapping: `UNKNOWN_PARTNER`,
  `SIGNATURE_INVALID`, `TIMESTAMP_SKEW`, `REPLAY_DETECTED` (401 each).
- `PartnerEnvelopeFilter` runs after authentication: strict structure
  validation (`EnvelopeValidator`) then identity (`PartnerIdentityVerifier`:
  `request.metadata.company` matches the authenticated partner
  case-insensitively; actor is `SERVICE` with id `<PARTNER_CODE>:CALLBACK`),
  otherwise `IDENTITY_MISMATCH` (403). It exposes the validated envelope and
  sets the correlation id in MDC/request/response for downstream handoff.
- `PartnerErrorWriter` renders every partner-chain rejection through
  `IntegrationErrorResponse` (`error-response.v1.schema.json`) with the clock
  formatted to UTC milliseconds; correlation id resolution prefers the
  exception, then MDC, request attribute and finally the request header.
- Blank/unconfigured key secrets fail closed: `resolveKey` returns empty and
  the request is rejected as `UNKNOWN_PARTNER`; secrets are never logged or
  returned.

---

## 5. Validation layers and error taxonomy

Validation runs in this order and stops at the first failing layer. M1 implements
the **Structure** and payload parts in Java (`EnvelopeValidator`): it mirrors
the JSON Schemas, constructs the typed envelope records and runs Bean Validation
on them. M3 implements the **Trust** layer in `PartnerAuthenticationFilter` /
`PartnerRequestVerifier` and the **Identity** check in `PartnerEnvelopeFilter` /
`PartnerIdentityVerifier`, wired in that order on `/api/partner/**` and
`/internal/integration/**`. Business **Semantic** checks (including
idempotency evaluation and state transitions) are applied by M5/M7/M9 on top of
the same error model; M4 supplies the persistence and idempotency primitives.

| Layer | Checks | Failure code(s) | HTTP |
|---|---|---|---|
| **Trust** | key id known, partner enabled, signature valid, timestamp within ±300s, replay not detected | `UNKNOWN_PARTNER`, `SIGNATURE_INVALID`, `TIMESTAMP_SKEW`, `REPLAY_DETECTED` | 401 / 403 |
| **Structure** | parses as JSON, envelope required fields/types/patterns, unknown fields rejected, `schemaVersion` supported, `messageType` known | `INVALID_ENVELOPE`, `UNSUPPORTED_SCHEMA_VERSION`, `UNKNOWN_MESSAGE_TYPE` | 400 |
| **Identity** | `metadata.company` matches partner; actor permitted for message type / resource ownership | `IDENTITY_MISMATCH` | 403 |
| **Semantic** | business rules (claim exists, belongs to actor, policy active, survey not already completed, amount limits), `causationId` points at a known request | `PAYLOAD_INVALID`, `DUPLICATE_REQUEST` (conflicting key), `PROCESSING_FAILED` | 400 / 404 / 409 / 422 |

Error bodies use
[`schemas/error-response.v1.schema.json`](../contracts/partner-integration/schemas/error-response.v1.schema.json):

```json
{
  "success": false,
  "error": {
    "code": "INVALID_ENVELOPE",
    "message": "Request envelope failed validation",
    "retryable": false,
    "correlationId": "6f1d2c3b-4a59-4e7b-8c0d-1e2f3a4b5c6d",
    "details": [
      { "field": "header.correlationId", "issue": "must be a valid UUID" }
    ]
  },
  "timestamp": "2026-12-30T10:15:30Z"
}
```

### Stable error codes

| Code | Meaning | HTTP | Retryable? |
|---|---|---|---|
| `INVALID_ENVELOPE` | missing/invalid envelope field or unknown field | 400 | no |
| `UNSUPPORTED_SCHEMA_VERSION` | `schemaVersion` not supported by this message type | 400 | no |
| `UNKNOWN_MESSAGE_TYPE` | message type not in the registry | 400 | no |
| `UNKNOWN_PARTNER` | key id / partner code not registered or partner disabled | 401 | no |
| `SIGNATURE_INVALID` | missing or bad signature | 401 | no |
| `TIMESTAMP_SKEW` | timestamp outside ±300s window | 401 | no |
| `REPLAY_DETECTED` | nonce/key replay window hit | 401 | no |
| `IDENTITY_MISMATCH` | company/actor does not match the authenticated principal | 403 | no |
| `PAYLOAD_INVALID` | payload failed message schema or business rules | 400 / 422 | no |
| `DUPLICATE_REQUEST` | same idempotency key, different payload | 409 | no |
| `PARTNER_UNAVAILABLE` | partner 5xx, timeout or circuit open during submit | 502 / 503 | yes (same key) |
| `TIMEOUT_EXCEEDED` | no callback within the configured timeout | 504 (status view) | manual re-submit |
| `PROCESSING_FAILED` | unexpected error applying the result | 500 | yes (queue retry) |
| `INTERNAL_ERROR` | unexpected server error | 500 | yes |

Duplicate with same key **and same payload hash** is not an error: the original
response is returned (`200` for callbacks, stored `202` body for submits).

---

## 6. Flows, state machine, retries and timeouts

### 6.1 Happy path

1. UI `POST /api/integration/claim-surveys` with JWT and envelope.
2. MS validates, creates `integration_request` (`RECEIVED` → `VALIDATED`),
   calls partner with signed envelope (`SUBMITTED`).
3. Partner returns `202` + `partnerReference`. MS stores it, transitions to
   `AWAITING_CALLBACK`, returns `202` to UI with `correlationId`.
4. Partner puts the result envelope into `partner-callbacks`.
5. Lambda receives a batch, verifies signature, calls MS internal callback.
6. MS checks idempotency/message dedupe, persists raw message
   (`CALLBACK_RECEIVED`), applies result (`APPLIED` → `COMPLETED`), returns
   `200`. Lambda deletes the message.
7. UI polls `GET /api/integration/requests/{correlationId}` until terminal.

### 6.2 States

`RECEIVED`, `VALIDATED`, `SUBMITTED`, `AWAITING_CALLBACK`,
`CALLBACK_RECEIVED`, `APPLIED`, `COMPLETED` (terminal), `FAILED` (terminal),
`TIMED_OUT` (terminal for the attempt), `DEAD_LETTERED` (terminal until replayed).

Allowed transitions are defined in `IntegrationStatus` (M4) and enforced with
`UPDATE ... WHERE correlation_id = ? AND status = ?` in
`IntegrationRequestService.transition`. The compare-and-set statement also
increments `@Version`, updates `updatedAt` and sets `completedAt` on terminal
targets; every applied transition appends an `integration_status_history` row
in the same transaction. Illegal transitions throw
`IllegalIntegrationTransitionException` before touching the database; a stale
expected status returns `applied=false` with the freshly read row and appends
no history. M7/M9 decide whether a stale transition is a duplicate response or
a no-op; callers must never re-apply a business effect on `applied=false`.

### 6.3 Retries and timeouts

| Failure | Behaviour |
|---|---|
| Submit connection reset / timeout / 5xx | MS retries same `idempotencyKey` with exponential backoff + jitter (max 2 retries, M5), then `FAILED` + `PARTNER_UNAVAILABLE` |
| Submit 4xx | no retry; `FAILED` with mapped code |
| Callback transient MS error / Lambda timeout | SQS redelivers (up to 3 receives), Lambda reports partial batch failure |
| Callback deterministic error | no in-Lambda retry; message exhausts receives into DLQ; MS records rejection when reachable |
| No callback | `@Scheduled` sweeper (M9) after timeout (default 30 min, configurable) marks `TIMED_OUT`, emits metric/alarm |
| DLQ message | alarm (depth ≥ 1); admin replay tool after fix (M9), idempotent by design |

### 6.4 Endpoints (implemented in M5/M7/M9/M12)

| Endpoint | Auth | Purpose |
|---|---|---|
| `POST /api/integration/claim-surveys` | JWT (`CUSTOMER`, `AGENT`, `ADMIN`) | submit envelope, returns `202 { correlationId, status, partnerReference }` |
| `GET /api/integration/requests/{correlationId}` | JWT (owner/agent/admin) | status + timeline view |
| `POST /internal/integration/callbacks` | Partner HMAC + Lambda service credential | apply callback envelope |
| `GET /api/admin/integration/dlq` | ADMIN | list dead-lettered/failed/timed-out requests |
| `POST /api/admin/integration/retry/{correlationId}` | ADMIN | create a new request from a retryable failed/timed-out/dead-lettered one |
| `POST /api/admin/integration/dlq/replay/{correlationId}` | ADMIN | replay a DLQ/dead-lettered request |

Existing responses keep the `ApiResponse` wrapper for `/api/**`; the partner
envelope schemas apply to message bodies exchanged with the partner, the queue
and Lambda.

---

## 7. Queue and infrastructure

Details in [ADR-0005](adr/0005-queue-topology-and-delivery.md). Summary:

| Item | v1 |
|---|---|
| Main queue | `partner-callbacks` (standard), retention 4 days, SSE |
| Dead-letter queue | `partner-callbacks-dlq`, retention 14 days |
| Redrive | `maxReceiveCount = 3` |
| Message attributes | `keyId`, `timestamp`, `signature`, `partnerCode`, `messageType`, `correlationId` |
| Producer | partner via cross-account `sqs:SendMessage` (v1); MS does not publish |
| Consumer | Lambda event source mapping: batch 10, window 5s, long poll 20s, partial batch failure on, visibility 60s, Lambda timeout 30s, reserved concurrency capped |
| Alarm | DLQ visible ≥ 1 (M11) |
| Local dev | ElasticMQ / LocalStack; app feature flag `app.integration.enabled=false` by default |
| IaC | `infra/` (queue, DLQ, IAM, event source mapping, alarms) — M6/M8/M11 |

Failures that are not retried (bad signature, bad envelope, unknown schema
version) go to DLQ only after being logged with `correlationId`/`messageId`, and
MS stores a rejection record where it is reachable.

---

## 8. Module roadmap

Each module is independently shippable and leaves the build green.
**M0-M12 are done.**

| # | Module | Status | Depends on | Deliverable |
|---|---|---|---|---|
| **M0** | **Contract & decisions** | **Done** | — | this document, 7 ADRs, 4 JSON Schemas, valid/invalid fixtures, validation tool |
| **M1** | **Envelope & validation core** | **Done** | M0 | Java records for envelope, message-type registry, Bean Validation, stable error codes, fixture-driven tests |
| **M2** | **Partner registry & config** | **Done** | M0 | `partner` table, per-partner endpoint/timeouts/version/key ids, seeded `XBANK` pointing at WireMock |
| **M3** | **Partner auth & trust** | **Done** | M1, M2 | separate ordered security filter chain, HMAC-SHA256 verify, timestamp/replay guards, identity mismatch checks, contract error responses, auth tests |
| **M4** | **Correlation & persistence** | **Done** | M1 | `integration_request`, `integration_message`, `idempotency_key`, status history entities/services, JSON payloads, `@Version`, compare-and-set transitions, MDC correlation filter |
| **M5** | **Outbound partner client & submit endpoint** | **Done** | M2, M4 | `PartnerClient`, RestClient timeouts, retry/circuit breaker/bulkhead, ACL mapper, `POST /api/integration/claim-surveys`, WireMock tests |
| **M6** | **Queue & messaging infrastructure** | **Done** | M0 | IaC for queue+DLQ+policy, local ElasticMQ profile, feature flag default off, setup docs |
| **M7** | **Callback ingress API** | **Done** | M1, M3, M4 | `POST /internal/integration/callbacks`: verify, dedupe, persist, state transition, return stored snapshot on duplicate |
| **M8** | **Lambda callback bridge** | **Done** | M6, M7 | Java 21 Lambda, SQS event source mapping, HMAC signature verify, partial batch failure, signed call to MS, LocalStack |
| **M9** | **Async lifecycle & recovery** | **Done** | M4, M7 | timeout sweeper (`AWAITING_CALLBACK → TIMED_OUT`), `GET /api/integration/requests/{id}`, admin retry/DLQ replay |
| **M10** | **UI for async status** | **Done** | M7, M9 | submit → pending state, polling with backoff, status badges/timeline, error states, tests |
| **M11** | **Observability & ops** | **Done** | all | Micrometer metrics, structured logs with correlation, DLQ/timeout alarms, runbook |
| **M12** | **Hardening & rollout** | **Done** | all | contract tests in CI, load test, security review, feature flag per partner, request size limit, startup validation, docs |

### M0 done definition (this change)

- [x] Architecture and contract document (`docs/architecture/PARTNER_INTEGRATION.md`)
- [x] ADR-0001 … ADR-0007 with rationale, alternatives and revisit triggers
- [x] JSON Schema v1: envelope, `CLAIM.SURVEY.REQUEST`, `CLAIM.SURVEY.RESULT`, error response
- [x] Valid and invalid fixtures with expected outcome + error taxonomy code
- [x] Fixture validation tool and documented validation command
- [x] No application code, config flag or dependency changed; existing tests untouched

### M1 done definition (envelope & validation core)

All code is under `com.insurance.insurancemgmt.integration.envelope`.

- [x] Immutable records: `IntegrationEnvelope`, `EnvelopeHeader`,
  `EnvelopeRequest`, `RequestMetadata`, `Actor`, `Money`,
  `ClaimSurveyRequestPayload`, `ClaimSurveyResultPayload`; sealed
  `IntegrationPayload` marker.
- [x] `IntegrationMessageType` + `MessageTypeRegistry`: wire names, supported
  schema versions and payload types; distinguishes `UNKNOWN_MESSAGE_TYPE` from
  `UNSUPPORTED_SCHEMA_VERSION`.
- [x] `EnvelopeValidator` (`validate(String | byte[] | JsonNode)`): strict JSON
  tree checks mirroring `envelope.v1.schema.json` and the two message schemas,
  message-specific header/metadata constants, conditional `COMPLETED` / `FAILED`
  result rules, and a Bean Validation pass over the constructed records.
  Optional null fields are omitted on serialization (`@JsonInclude(NON_NULL)`),
  so records round-trip back through the strict schemas.
- [x] Stable error model: `IntegrationErrorCode`, `IntegrationErrorDetail`,
  `IntegrationException`, `IntegrationErrorResponse` matching
  `error-response.v1.schema.json`; retryability and the error catalog are tested
  against the schema enum.
- [x] Tests: all 17 M0 fixtures through the Java validator, serialization
  round-trips, and validator edge cases (`PartnerContractFixtureTest`,
  `EnvelopeValidatorTest`).

### M2 done definition (partner registry & config)

All code is under `com.insurance.insurancemgmt.integration.config`.

- [x] `partner` table via `Partner` entity: code, name, enabled, base URL,
  connect/read timeouts, callback timeout, schema version, auth type, active and
  next key ids, created/updated timestamps. **Secrets are never stored.**
- [x] `IntegrationProperties` (`app.integration.partners[]`) and
  `PartnerAuthType` (`HMAC_SHA256`); `PartnerDefinition.toString()` masks both
  secret values. Unset timeouts/version/auth type fall back to safe defaults.
- [x] `PartnerRegistry`: case-insensitive lookup, `requireEnabled` treats missing
  and disabled partners alike (`UNKNOWN_PARTNER`), and `secretFor(partner, keyId)`
  resolves only the configured active/next secret.
- [x] `PartnerSeeder`: upserts every configured partner on startup only when
  `app.integration.enabled=true`; idempotent; uppercases code and strips trailing
  slashes from the base URL; rejects incomplete definitions before saving.
- [x] `IntegrationConfig`: wires the validator, registry and seeder only when the
  flag is true. With the default `false` none of these beans exist and startup is
  unchanged.
- [x] Shipped `XBANK` defaults: `http://localhost:8090` (WireMock), connect
  timeout `2000` ms, read timeout `5000` ms, callback timeout `1800` s,
  `schemaVersion=1.0`, `authType=HMAC_SHA256`, active key id `xbank-2026-01`,
  optional next key id. Secrets come from `XBANK_ACTIVE_KEY_SECRET` /
  `XBANK_NEXT_KEY_SECRET` (see `.env.example`).
- [x] Tests: config gating and binding (`IntegrationConfigTest`), registry
  behavior (`PartnerRegistryTest`), upsert logic (`PartnerSeederTest`), and a
  full-context test with an isolated H2 database
  (`PartnerRegistryIntegrationTest`).

### M3 done definition (partner auth & trust)

All code is under `com.insurance.insurancemgmt.integration.security`, with
supporting additions in `envelope` (`PayloadHash`), `config` (`PartnerKey`,
`PartnerRegistry.resolveKey`, `PartnerRepository.findByActiveKeyIdOrNextKeyId`)
and `web` (`CorrelationIdFilter`).

- [x] `PartnerSecurityConfig`: stateless `SecurityFilterChain` ordered `@Order(1)`
  matched to `/api/partner/**` and `/internal/integration/**`, `hasRole("PARTNER")`,
  CSRF/CORS/basic/form/logout/request-cache disabled; existing JWT chain
  unchanged. Filters constructed inside the chain to avoid Boot auto-registration.
- [x] `PartnerAuthenticationFilter` + `CachedBodyHttpServletRequest`: exact raw
  body buffered once for HMAC and downstream JSON reading; authenticated
  `PartnerPrincipal` stored in the security context and request attribute.
- [x] `PartnerHmacSigner`: canonical `v1=<hex>` lowercase signature, `v1=` +
  HMAC-SHA256 over `timestamp + "\n" + lowercaseHex(SHA_256(rawBodyBytes))`,
  constant-time comparison, timestamp formatter; fixed vectors and rotation tested.
- [x] `PartnerRequestVerifier`: key id/partner/secret resolution → signature →
  strict UTC timestamp + ±300s window → replay registration; errors map to
  `UNKNOWN_PARTNER`, `SIGNATURE_INVALID`, `TIMESTAMP_SKEW`, `REPLAY_DETECTED`
  with 401 and no secret leakage.
- [x] `ReplayGuard` + `InMemoryPartnerReplayGuard`: bounded (50,000 entries),
  expiring, synchronized in-memory guard keyed by key id + signature; expired
  entries purged and oldest-expiring evicted when full (single-instance v1).
- [x] `PartnerEnvelopeFilter` + `PartnerIdentityVerifier`: structure validation
  then identity verification (`metadata.company` matches authenticated partner
  case-insensitively; actor `SERVICE` id `<PARTNER_CODE>:CALLBACK`), exposes
  validated envelope/principal attributes, sets correlation MDC/request/response
  and restores previous MDC in `finally`.
- [x] `PartnerErrorWriter`: writes `error-response.v1.schema.json` bodies with
  contract HTTP status, UTC millisecond timestamp and correlation resolution
  (exception → MDC → request attribute → request header).
- [x] Flag-gated by `app.integration.enabled=true`; disabled default verified in
  `PartnerFeatureFlagIntegrationTest`.
- [x] Tests: `PayloadHashTest` (2), `PartnerHmacSignerTest` (5),
  `InMemoryPartnerReplayGuardTest` (5), `PartnerRequestVerifierTest` (10),
  `PartnerIdentityVerifierTest` (4), `PartnerErrorWriterTest` (6),
  `PartnerSecurityIntegrationTest` (10, via test-only controller outside the
  component-scan package), plus `PartnerRegistryTest` expansion for `resolveKey`.

### M4 done definition (correlation & persistence)

All code is under `com.insurance.insurancemgmt.integration.persistence`, plus
`com.insurance.insurancemgmt.integration.web.CorrelationIdFilter`.

- [x] Entities/tables: `IntegrationRequest` (`integration_request`, unique
  `correlation_id`, status/partner indexes, JSON `request_payload`, `@Version`,
  timestamps), `IntegrationMessage` (`integration_message`, unique
  `(partner_code, message_id)`, raw JSON payload), `IdempotencyKey`
  (`idempotency_key`, unique `(partner_code, idempotency_key)`, request hash,
  response snapshot/status, expiry) and `IntegrationStatusHistory`
  (`integration_status_history`, append-only timeline). JSON columns use
  Hibernate `@JdbcTypeCode(SqlTypes.JSON)` (JSONB on PostgreSQL).
- [x] `IntegrationStatus`: all ten statuses, allowed transitions and
  `requireTransition`; illegal transition throws
  `IllegalIntegrationTransitionException`; unknown request throws
  `IntegrationRequestNotFoundException`.
- [x] `IntegrationRequestService`: create with initial history row; transactional
  compare-and-set transition (`UPDATE ... WHERE correlation_id = ? AND status = ?`)
  that increments `version`, sets `updatedAt`/`completedAt`, appends history on
  success and returns `applied=false` with current row on a stale expected status.
- [x] `IntegrationMessageService`: records inbound raw message with normalized
  partner code; duplicate `(partner_code, message_id)` raises the database unique
  constraint (`DataIntegrityViolationException`); lookup/dedupe/query helpers.
- [x] `IdempotencyService`: `evaluate` reports new vs replay by request hash and
  raises `DUPLICATE_REQUEST` (409) for same key + different hash; `remember`
  stores the first hash/snapshot and returns the existing row for a same-hash
  retry.
- [x] `CorrelationIdFilter`: registered only when enabled at
  `Ordered.HIGHEST_PRECEDENCE + 10`; validates/normalizes incoming UUID or
  generates one, sets MDC/request attribute/response `X-Correlation-Id`, restores
  previous MDC in `finally`.
- [x] `IntegrationPersistenceConfig` wires the three services and filter only
  when enabled; `IntegrationConfig` supplies the UTC `Clock` bean
  (`@ConditionalOnMissingBean(Clock.class)`). Entities/repositories remain mapped
  when disabled but are not used.
- [x] Tests: `IntegrationStatusTest` (5), `IntegrationPersistenceIntegrationTest`
  (12, isolated H2 database), `CorrelationIdFilterTest` (6).

### M5 done definition (outbound partner client & submit endpoint)

All code is under `com.insurance.insurancemgmt.integration.client` and
`com.insurance.insurancemgmt.integration.web`, with additions in
`com.insurance.insurancemgmt.integration.config` (resilience settings) and
`com.insurance.insurancemgmt.integration.persistence` (CAS partner-reference
and failure metadata methods).

- [x] `PartnerClient` interface: outbound partner boundary with signed
  `submit(partner, keyId, secret, rawBody, correlationId)`.
- [x] `XBankPartnerClient`: RestClient implementation with per-partner
  connect/read timeouts, HMAC signing of each attempt over exact request bytes,
  exponential backoff + jitter retries (max 2 retries, 3 attempts) for
  connection/timeout/5xx only, never 4xx; per-partner circuit breaker and
  bulkhead; `PARTNER_UNAVAILABLE` (503) on final failure; 4xx mapping to
  `PAYLOAD_INVALID`/`DUPLICATE_REQUEST`/`SIGNATURE_INVALID`.
- [x] `PartnerResilience` + `PartnerResilienceRegistry`: per-partner circuit
  breaker (closed/open/half-open) and bulkhead semaphore shared across calls.
- [x] `PartnerClientException`, `PartnerSubmitResult`, `SurveyResultOutcome`,
  `XBankMapper` (ACL), `XBankSubmitResponse` (partner-owned DTO).
- [x] `IntegrationProperties.Resilience`: resilience defaults
  (maxRetries=2, backoff, circuit threshold/duration, bulkhead concurrency,
  idempotency expiration) with safe fallbacks for non-positive values.
- [x] `SubmitClaimSurveyService`: validate envelope → check `CLAIM.SURVEY.REQUEST`
  → resolve enabled partner → verify `metadata.company` and JWT actor
  (`USER`, id matches, role matches) → idempotency → create `RECEIVED` →
  `VALIDATED` → `SUBMITTED` → call partner → `SUBMITTED → AWAITING_CALLBACK`
  with partner reference → remember idempotency snapshot (202). On partner
  failure: `SUBMITTED → FAILED` with mapped code and remembered snapshot.
- [x] `IntegrationSubmitController`: `POST /api/integration/claim-surveys`,
  JWT (`ADMIN`/`AGENT`/`CUSTOMER`), returns `ApiResponse` with
  `SubmitClaimSurveyResponse` (`correlationId`, `status`, `partnerReference`).
- [x] `IntegrationExceptionHandler`: `@RestControllerAdvice` mapping
  `IntegrationException` to `IntegrationErrorResponse` contract bodies,
  reusing `PartnerErrorWriter` correlation resolution.
- [x] `SecurityConfig`: `/api/integration/**` role matcher
  (`hasAnyRole('ADMIN', 'AGENT', 'CUSTOMER')`).
- [x] Tests: `PartnerResilienceTest` (4), `XBankMapperTest` (3),
  `XBankPartnerClientTest` (9), `SubmitClaimSurveyIntegrationTest` (11,
  full-app MockMvc + WireMock against isolated H2).

### M6 done definition (queue & messaging infrastructure)

- [x] `infra/terraform/`: Terraform for SQS `partner-callbacks` (4-day
  retention, 60s visibility), `partner-callbacks-dlq` (14-day retention),
  redrive `maxReceiveCount = 3`, queue policy scoped to partner principal
  `sqs:SendMessage` with `aws:SourceArn` condition; variables, outputs, README.
- [x] `infra/local/`: Docker Compose + ElasticMQ config defining the same
  queue/DLQ/redrive topology for local development without AWS.
- [x] `infra/README.md`: setup docs for both local and production.
- [x] Feature flag `app.integration.enabled` remains `false` by default; no
  queue consumer or Lambda is active unless enabled.

### M7 done definition (callback ingress API)

All code is under `com.insurance.insurancemgmt.integration.web`.

- [x] `CallbackIngressController`: `POST /internal/integration/callbacks`,
  `hasRole('PARTNER')`, protected by the existing M3 partner security chain.
- [x] `CallbackIngressService`: non-transactional orchestrator that validates
  envelope, enforces `CLAIM.SURVEY.RESULT`, checks message-level dedupe
  (`(partner_code, message_id)`), checks idempotency (same key + same payload
  replays stored snapshot; different hash → `409 DUPLICATE_REQUEST`), and
  delegates persistence to a transactional service.
- [x] `CallbackTransactionService` (`@Transactional REQUIRES_NEW`): persists
  raw inbound message, applies semantic checks (causationId matches request
  messageId, partner code matches, claimNumber matches request payload,
  partnerReference matches when present, state is `AWAITING_CALLBACK` or
  `CALLBACK_RECEIVED`), applies state machine transitions
  (`AWAITING_CALLBACK → CALLBACK_RECEIVED → APPLIED → COMPLETED` or
  `→ CALLBACK_RECEIVED → FAILED` with `SURVEY_FAILED` code), remembers
  idempotency snapshot.
- [x] `CallbackRejectionRecorder`: separate `@Transactional REQUIRES_NEW`
  service for best-effort audit recording of rejected inbound messages.
- [x] `CallbackResponse`: `correlationId`, `status`, `partnerReference` DTO.
- [x] Tests: `CallbackIngressIntegrationTest` (8, full-app MockMvc through
  the real partner HMAC security chain against isolated H2).

### M8 done definition (Lambda callback bridge)

All code is under `infra/lambda/`.

- [x] `CallbackBridgeHandler`: AWS Lambda `RequestHandler<SQSEvent, SQSBatchResponse>`
  that consumes messages from the `partner-callbacks` SQS queue.
- [x] HMAC-SHA256 signature verification of each SQS message using partner key
  from SQS message attributes (`keyId`, `timestamp`, `signature`).
- [x] Signed call to MS internal callback endpoint (`POST /internal/integration/callbacks`)
  with Lambda service credentials (`X-Lambda-Key-Id`, `X-Lambda-Timestamp`,
  `X-Lambda-Signature`).
- [x] Partial batch failure reporting: failed message IDs returned in
  `SQSBatchResponse` so SQS retries only failed messages.
- [x] LocalStack Docker Compose for local development without AWS.
- [x] The MS-side `/internal/integration/**` chain also requires the Lambda
  service credential (`X-Lambda-*` headers verified fail-closed by
  `LambdaRequestVerifier`) in addition to the fresh partner signature.
- [x] Tests: `CallbackBridgeHandlerTest` (8, valid message processing, invalid
  signature → batch failure, missing headers → batch failure, unknown key id →
  batch failure).

### M9 done definition (async lifecycle & recovery)

All code is under `com.insurance.insurancemgmt.integration.web` and
`com.insurance.insurancemgmt.integration.persistence`.

- [x] `CallbackTimeoutSweeper`: `@Scheduled` sweeper (every 5 minutes) that
  transitions `AWAITING_CALLBACK` requests past the callback timeout to
  `TIMED_OUT`.
- [x] `IntegrationRequestRepository.findByStatusAndUpdatedAtBefore`: finds stale
  awaiting requests by status and `updatedAt` cutoff.
- [x] `IntegrationStatusQueryController`: `GET /api/integration/requests/{id}`
  returns `RequestStatusView` with status, partner reference, failure details,
  and full transition timeline.
- [x] `IntegrationAdminController`: `POST /api/admin/integration/retry/{id}`
  and `POST /api/admin/integration/dlq/replay/{id}` for admin retry of
  `FAILED`/`TIMED_OUT`/`DEAD_LETTERED` requests; `GET /api/admin/integration/dlq`
  lists dead-lettered/failed/timed-out requests.
- [x] `RequestStatusView`, `RetryResponse`, `DlqEntry` DTOs.
- [x] `IntegrationLifecycleConfig`: wires sweeper and config behind feature flag.
- [x] Tests: `CallbackTimeoutSweeperTest` (2), `IntegrationAdminControllerTest`
  (5), `IntegrationStatusQueryControllerTest` (2).

### M10 done definition (UI for async status)

All code is under `frontend/src` (`types`, `lib`, `hooks`, `components`, `pages`).

- [x] Envelope/status types and API client helpers: `ClaimSurveyEnvelope`,
  `IntegrationStatus`, `IntegrationRequestStatus`, `IntegrationDlqEntry`; API
  functions for submit, status, DLQ list, retry and replay
  (`services/api.ts`).
- [x] `lib/integration.ts`: envelope builder (UUID ids, IST/UTC timestamp,
  idempotency key, portal source per role), status labels/failure helpers,
  terminal statuses and polling backoff helper.
- [x] `hooks/useIntegrationStatus.ts`: polls
  `GET /api/integration/requests/{correlationId}` with exponential backoff,
  stops on terminal status or unmount, exposes error/retry state.
- [x] `components/integration/ClaimSurveyPanel.tsx`: submit form on claim
  detail, pending state, status badge, timeline, failure/timeout message and
  resubmit/recovery affordance; wired into `pages/shared/ClaimDetail.tsx`.
- [x] `components/integration/IntegrationStatusBadge.tsx` and
  `IntegrationTimeline.tsx` render contract statuses and history.
- [x] `pages/admin/IntegrationDlq.tsx`: admin-only DLQ list with retry/replay
  actions wired into routing/navigation (`App.tsx`).
- [x] Tests: `lib/integration.test.ts`, `hooks/useIntegrationStatus.test.tsx`,
  `components/integration/ClaimSurveyPanel.test.tsx`,
  `pages/admin/IntegrationDlq.test.tsx`, plus route/API assertions in
  `App.test.tsx` and `services/api.test.ts`.

### M11 done definition (observability & ops)

- [x] `IntegrationMetrics` (Micrometer): counters/timers
  `integration.submit.requests`, `integration.submit.duration`,
  `integration.callback.requests`, `integration.callback.duration`,
  `integration.timeouts`, `integration.recovery.requests`,
  `integration.errors`; wired only when the feature flag is enabled.
- [x] Structured key=value logs with correlation id and event names:
  `integration_submit_completed|integration_submit_failed`,
  `integration_callback_completed|integration_callback_failed`,
  `integration_timeout|integration_timeout_failed`,
  `integration_recovery_completed|integration_recovery_failed`.
- [x] Actuator exposure (`health,info,metrics,prometheus`): health public, all
  other actuator endpoints ADMIN-only (`SecurityConfig`).
- [x] Terraform CloudWatch alarms: DLQ depth `>= 1`, callback Lambda errors,
  timeout sweeper failures (`infra/terraform/monitoring.tf`).
- [x] Runbook: `docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md` (alarms, DLQ
  replay, retry, key rotation, disable rollout, escalation).
- [x] Tests: `IntegrationMetricsTest`, `ObservabilityIntegrationTest`.

### M12 done definition (hardening & rollout)

- [x] Contract fixtures validated in CI (`docs/contracts/partner-integration`
  `validate_fixtures.py`, 17/17) alongside backend, Lambda and frontend jobs
  (`.github/workflows/ci.yml`).
- [x] k6 load-test profile `loadtest/partner-integration.k6.js` + README
  (submit + status polling, thresholds, env knobs; syntax-checked locally,
  not executed without `k6`/live WireMock).
- [x] Security review: `docs/security/PARTNER_INTEGRATION_SECURITY_REVIEW.md`
  (threat model, controls, residual risks, sign-off checklist).
- [x] Per-partner rollout flag: `XBANK_ENABLED` seeds the partner disabled and
  submit returns `UNKNOWN_PARTNER` with no rows or outbound calls
  (`PartnerRolloutIntegrationTest`).
- [x] Request body size limit: `app.integration.max-request-bytes`
  (`INTEGRATION_MAX_REQUEST_BYTES`, default 65536) enforced on the submit
  endpoint and partner/Lambda chain, mapped to `PAYLOAD_INVALID` (400)
  (`CachedBodyHttpServletRequest`, `RequestBodyTooLargeException`,
  `CachedBodyHttpServletRequestTest`, `RequestHardeningIntegrationTest`).
- [x] Fail-fast startup validation: `IntegrationConfigurationValidator` +
  `IntegrationStartupValidator` check secrets, rotation pairing, base URLs,
  unique partner codes and Lambda credentials without echoing secret values;
  `PartnerSeeder` validates all partners before writing any row
  (`IntegrationConfigurationValidatorTest`, `IntegrationConfigTest`,
  `PartnerSeederTest`).
- [x] Config hardening: resilience env bindings with safe defaults; secret
  masking in `toString()`; `IntegrationProperties`/`PartnerDefinition`
  normalize blank secrets and invalid defaults.
- [x] Docs `.env.example`, `README.md`, `docs/TESTING.md`,
  `docs/architecture/SYSTEM_ARCHITECTURE.md` and the external review guide
  updated with final measured counts.

> **Measured at M12:** backend **323 tests in 48 suites**; Lambda module
> **1 suite / 8 tests**; contract fixtures **17/17** validating; frontend
> **13 files / 112 Vitest tests**, `npx tsc --noEmit` and `npm run lint`
> clean.

### Testing note (flag off)

With `app.integration.enabled=false` (the default), no integration config,
validator, registry, seeder, security chain, partner filter, correlation filter,
metrics, controller, timeout sweeper or persistence service bean exists. JPA
entities/repositories are still mapped
and registered, so `ddl-auto=update` can create the tables, but no row is read
or written. Partner and internal paths are not matched by a partner chain and
fall through to the existing JWT entry point with its existing 401 shape and no
`X-Correlation-Id` header.

> **Configuration note.** Spring Boot binds an indexed list from the first
> property source that defines any of its elements; a higher-precedence source
> that sets only some `app.integration.partners[0].*` keys replaces the whole
> list instead of merging it. Keep the partner list in one property source (the
> shipped `application.properties` does) and override values through the env
> placeholders it declares (`XBANK_BASE_URL`, `XBANK_ACTIVE_KEY_SECRET`, ...).

---

## 9. Partner onboarding checklist (to be completed with X Bank)

- [ ] Confirm flow direction: sync submit + async callback via our SQS queue
- [ ] Exchange base URL, sandbox credentials, key ids and rotation process
- [ ] Confirm HMAC string-to-sign / header names (or agree mTLS / OAuth2)
- [ ] Confirm whether partner echoes our `correlationId` and `causationId`
- [ ] Confirm the real message types and payload field list for the pilot flow
- [ ] Partner AWS account/principal for the `partner-callbacks` queue policy
- [ ] Agree retry/idempotency expectations (partner dedupes on our idempotency key)
- [ ] Agree callback timeout (default 30 min) and error code handling
- [ ] Agree schema governance: who publishes a version, deprecation window

## 10. Open questions

1. **First vertical slice.** The contract uses a motor claim survey as the
   reference profile. Confirm this is the first real flow (vs policy issuance
   confirmation or premium financing).
2. **Partner echo of `correlationId`.** If X Bank cannot echo it, add a
   partner-reference → correlation mapping in the ACL (does not change envelope).
3. **Auth mechanism.** HMAC is the default; confirm the partner supports it or
   agree mTLS / OAuth2 client credentials.
4. **Ordering.** Standard queue assumed; if multiple result events per claim
   must arrive in order, switch to FIFO with `MessageGroupId = correlationId`.
5. **AWS availability.** No live AWS account today; M6/M8 use LocalStack /
   ElasticMQ locally and remain disabled in default config.
6. **Partner payload schema.** All payload field names in Section 3 are the
   reference profile pending the partner's real specification.
