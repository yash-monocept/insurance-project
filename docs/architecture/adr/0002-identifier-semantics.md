# ADR-0002: Identifier semantics

- **Status:** Accepted
- **Date:** 2026-12-30
- **Module:** M0 (contract), implemented in M4 (persistence)

## Context

The sketch has `request.metadata.corecationid` (correction: `correlationId`).
A single ID is not enough once there are retries, callbacks and a queue: support
must be able to trace a business action across four systems, and each hop must
be distinguishable from the message that caused it.

## Decision

Four identifiers with distinct jobs:

| Field | Who creates it | Scope | Purpose |
|---|---|---|---|
| `messageId` | sender of each message | one message, globally unique (UUID v4) | dedupe, audit, `causationId` target |
| `correlationId` | UI/MS edge on first submission | one business transaction across all hops (UUID v4) | stitch UI → MS → partner → SQS → Lambda → MS; support lookups |
| `causationId` | sender of each derived message | `messageId` of the message that caused this one; `null` for the first | reconstruct the chain; detect orphan callbacks |
| `idempotencyKey` | originator of the business effect | one business effect; stable across retries | exactly-once *effect* over at-least-once delivery |

Rules:

1. **`correlationId` never changes** as the message moves between hops. The UI
   sends it, MS stores it, MS sends it to the partner, the partner echoes it in
   the callback, SQS carries it, Lambda forwards it, MS matches it on the
   `integration_request` row.
2. **A new business action gets a new `correlationId`**, even for the same claim
   (e.g. a second survey request after a rejected one). Retrying the same action
   keeps the `correlationId` and reuses the `idempotencyKey`.
3. **`idempotencyKey` is not `messageId`.** A retry is a new message with a new
   `messageId` but the same `idempotencyKey`; the receiver dedupes on
   `(partner_code, idempotencyKey)`.
4. **Callback `causationId` = request `messageId`.** A callback that does not
   point at a known request is rejected as an orphan (`INVALID_ENVELOPE` /
   `IDENTITY_MISMATCH` in M1/M7).
5. The HTTP header `X-Correlation-Id` mirrors `header.correlationId` on every
   REST hop so logs carry it. W3C Trace Context (`traceparent`) is separate and
   technical; correlation is business-level. Both are logged (M11).
6. Timestamps are ISO-8601 UTC with a trailing `Z` and second or millisecond
   precision (`2026-12-30T10:15:30Z`).

## Implementation notes (M3/M4)

- `CorrelationIdFilter` (M4, registered only when
  `app.integration.enabled=true`, order `HIGHEST_PRECEDENCE + 10`) validates
  and lowercases an incoming `X-Correlation-Id` UUID (v1–v8) or generates a
  new UUID, puts it in MDC key `correlationId` and request attribute
  `CorrelationIdFilter.ATTRIBUTE`, and mirrors it in the response header. The
  previous MDC value is restored in `finally`.
- `PartnerEnvelopeFilter` (M3) sets MDC/request/response from the validated,
  signed envelope's `header.correlationId` for partner requests so structure
  and identity errors before the envelope is parsed fall back to the filter's
  correlation id; it also restores previous MDC.
- `PartnerErrorWriter` echoes a correlation id in error bodies, preferring the
  exception's validated id, then MDC, request attribute, and request header.
- Storage (M4): `integration_request.correlation_id` is unique (plus status and
  partner indexes); `integration_message` has unique `(partner_code,
  message_id)` and indexes `correlation_id`; `idempotency_key` has unique
  `(partner_code, idempotency_key)` and stores a 64-char lowercase hex SHA-256
  request hash (`PayloadHash`, shared with HMAC signing). `IntegrationMessage`
  and `IntegrationRequest` persist the JSON bytes/payload with
  `@JdbcTypeCode(SqlTypes.JSON)`. `causationId` is persisted on messages and
  checked syntactically by M1; orphan-callback lookup is still M7.

## Rejected alternatives

- **Use `messageId` as the correlation ID.** A retry or a follow-up event would
  look like a new business transaction.
- **Server-generated correlation only on callback.** The partner could not
  correlate its result to the original request without an extra mapping table;
  echoing our correlation ID is a contract requirement.
- **One overloaded `requestId`.** Leads to the exact confusion the sketch's
  spelling shows.

## Consequences

- PostgreSQL stores `correlation_id` unique on `integration_request`;
  `integration_message.message_id` and `(partner_code, idempotency_key)` are
  unique.
- If the real X Bank contract turns out not to echo `correlationId`, we keep a
  small `partner_reference → correlationId` mapping table instead of changing
  the contract. That is a partner-config/ACL concern (M5), not an envelope
  change.
