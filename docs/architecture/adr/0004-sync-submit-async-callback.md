# ADR-0004: Synchronous submit, asynchronous callback through SQS + Lambda

- **Status:** Accepted (pending partner sign-off)
- **Date:** 2026-12-30
- **Modules:** M0 (contract), M5 (submit), M7/M8 (callback), M9 (lifecycle)

## Context

The sketch shows: UI → MS → X Bank/car client ("put request"); the client sends
an asynchronous response to AWS SQS/DLQ; Lambda pulls from SQS and calls MS
("request:1"). The response to a submit is therefore not the business result.

## Decision

Follow the sketch. Three steps:

1. **Submit (synchronous, short).** UI calls MS with the envelope (JWT). MS
   validates and persists an `integration_request` in `RECEIVED`, calls the
   partner synchronously with a signed envelope and `idempotencyKey`, honours
   connect/read timeouts (default 2s / 5s, per-partner config), and expects
   `202 Accepted` with a `partnerReference` (or `200` with the same meaning).
   MS stores the reference, moves to `AWAITING_CALLBACK` and returns
   `202 { correlationId, status: "AWAITING_CALLBACK", partnerReference }` to
   the UI. The UI never waits for the survey result.
2. **Callback (asynchronous, durable).** The partner puts the result envelope
   into our callback SQS queue (cross-account `SendMessage`). SQS holds it even
   if MS is down. Lambda consumes the queue, verifies the partner signature,
   calls MS's internal callback endpoint with a signed service request, and
   deletes the message only when MS acknowledges it.
3. **Apply and notify.** MS dedupes, persists the raw message, applies the
   result through the state machine (ADR-0006), and updates the request to
   `COMPLETED`/`FAILED`. The UI polls the status endpoint (M10).

**Outbound failure handling.** Submit may be retried by MS only for connection
reset, timeout and 5xx, with the **same** `idempotencyKey` so the partner can
dedupe; 4xx is never retried. A per-partner circuit breaker and bulkhead prevent
one dead partner from exhausting MS threads (M5). If submit still fails, the
request ends `FAILED` with `PARTNER_UNAVAILABLE` and the UI can retry as a new
attempt.

**What Lambda does not do.** Lambda does not call the partner, does not touch
PostgreSQL, and does not contain business rules. It is a verified,
retrying HTTP bridge between SQS and MS. If the team later decides operating
Lambda is not worth it, a Spring poller consuming the same queue can replace it
without changing the contract or MS endpoints; recorded as the alternative in
M6/M8.

**Where the old plan was wrong.** The first version of the module plan had MS
publishing to SQS through a transactional outbox. With the partner writing to
the queue directly (per the sketch), MS is not a producer in v1, so the outbox
is not needed. It comes back only if we later move outbound requests onto a
queue (Reading B). M6 is therefore "queue + local harness", not "outbox".

## Rejected alternatives

- **Fully synchronous submit + result.** The partner does not offer it for
  surveys, and a long HTTP call would tie up UI and MS threads.
- **MS enqueues outbound requests; Lambda calls partner (Reading B).** Valid,
  but contradicts the sketch and pushes the partner's async reply back onto an
  MS HTTP endpoint without the queue's durability. Revisit if the partner's
  outbound API is unreliable or rate-limited.
- **Partner calls MS callback endpoint directly (no SQS/Lambda).** Loses load
  shedding and buffering during MS restarts; also requires exposing MS to the
  partner.
- **Everything through SQS including the UI submit.** The UI needs an immediate
  `202`; introducing a queue before the first partner call adds latency and a
  second failure point for no benefit.

## Consequences

- The UI contract is async from day one: `202` + status polling.
- MS must expose an internal callback endpoint reachable from Lambda, not from
  the internet.
- Partner onboarding includes queue-policy setup (M6) and key exchange (M3).
