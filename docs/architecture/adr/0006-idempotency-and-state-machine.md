# ADR-0006: Idempotency, delivery semantics and the integration state machine

- **Status:** Accepted
- **Date:** 2026-12-30
- **Modules:** M0 (contract), M4 (persistence), M7/M9 (application)

## Context

SQS delivers at least once; Lambda retries; partners retry submissions; users
click twice. Every one of those can deliver the same business effect more than
once. The flow is also long-running (submit → wait → callback → apply), so
"status" must be an explicit machine, not a nullable string.

## Decision

**Delivery semantics:** at-least-once transport, exactly-once *effect* via
idempotency + compare-and-set state transitions.

**Idempotency.**

- Every request carries `idempotencyKey` (stable across retries, new key for a
  new business effect). The partner callback carries its own key (or reuses the
  originating key for the result; the contract fixes `idempotencyKey` in
  `header` for both).
- MS stores `idempotency_key (partner_code, key, request_hash, request_id,
  response_snapshot, created_at, expires_at)` with a unique constraint on
  `(partner_code, key)`.
- First delivery: process and store the response snapshot.
  Duplicate with same `request_hash`: return the stored response (`200`) and
  do not re-apply. Duplicate with different payload hash:
  `409 DUPLICATE_REQUEST`.
- At the message level, `(partner_code, message_id)` unique in
  `integration_message` catches redelivered SQS messages before any business
  logic runs.

**State machine** (`integration_request.status`):

```
RECEIVED ──► VALIDATED ──► SUBMITTED ──► AWAITING_CALLBACK ──► CALLBACK_RECEIVED ──► APPLIED ──► COMPLETED
   │             │             │                │                      │
   └─────────────┴─────────────┴────────────────┴──────────────────────┴──► FAILED
                                                │
                                                ├──► TIMED_OUT (sweeper)
                                                └──► DEAD_LETTERED (DLQ)
```

- Allowed transitions are enforced in one place (M4/M9); every transition is a
  compare-and-set update: `UPDATE ... WHERE correlation_id = ? AND status = ?`.
  Zero rows updated means someone else already moved it — re-read and decide.
- `@Version` optimistic locking on the entity as a second guard.
- Every transition appends to an `integration_status_history` table (mirrors
  `claim_status_history`) for the UI timeline and audit.
- Callback application requires the row to be in `AWAITING_CALLBACK` (or
  `CALLBACK_RECEIVED` for retry-safe resume). Any other state is a no-op or a
  duplicate response, never a second business effect.

**Timeout.** A `@Scheduled` sweeper (M9) moves `AWAITING_CALLBACK` rows older
than the configured timeout to `TIMED_OUT` and raises a metric/alert. Default
proposed timeout: 30 minutes for survey requests, configurable per message type
in partner config. There is no silent forever-pending state.

**Persistence of raw messages.** Both outbound request and inbound callback
payloads are stored as `JSONB` on `integration_request` / `integration_message`
(with a retention policy, M11/M12). A crash after SQS receive and before MS
acknowledgement leaves the message in flight, so it is redelivered, not lost.

## Implementation notes (M4)

Code lives in `com.insurance.insurancemgmt.integration.persistence`, with the
correlation filter in `com.insurance.insurancemgmt.integration.web`.

- **Tables/entities:** `integration_request` (unique `correlation_id`, status
  and partner indexes, JSON `request_payload`, `@Version`, nullable
  `partner_reference`/`failure_code`/`failure_message`, created/updated/
  completed timestamps), `integration_message` (unique
  `(partner_code, message_id)`, raw JSON payload, correlation index),
  `idempotency_key` (unique `(partner_code, idempotency_key)`, 64-char SHA-256
  request hash, nullable request id/response snapshot/response status/expiry)
  and `integration_status_history` (request FK, previous/new status, reason,
  changed-at). JSON columns use Hibernate `@JdbcTypeCode(SqlTypes.JSON)`, which
  maps to PostgreSQL JSONB.
- **State machine:** `IntegrationStatus` owns the allowed transitions:
  `RECEIVED → VALIDATED → SUBMITTED → AWAITING_CALLBACK → CALLBACK_RECEIVED →
  APPLIED → COMPLETED`; non-terminal states may fail to `FAILED`;
  `AWAITING_CALLBACK` may also go to `TIMED_OUT` or `DEAD_LETTERED`;
  `CALLBACK_RECEIVED` may go to `DEAD_LETTERED`; all other targets are
  terminal. `requireTransition` throws `IllegalIntegrationTransitionException`
  before any database write; missing rows throw
  `IntegrationRequestNotFoundException`.
- **Compare-and-set:** `IntegrationRequestService.transition` calls
  `IntegrationRequestRepository.compareAndSetStatus`:
  `UPDATE ... SET status=:next, version=version+1, updatedAt=:now,
  completedAt=:completedAt WHERE correlationId=:id AND status=:expected`.
  `completedAt` is set only when the target is terminal. One updated row
  appends an `integration_status_history` row in the same transaction and
  returns `IntegrationTransitionResult(applied=true, current)`; zero rows
  re-reads the row and returns `applied=false` with no history entry.
  `createRequest` starts in `RECEIVED` and writes the initial history row.
- **Messages:** `IntegrationMessageService.recordInbound` normalizes partner
  code and inserts the raw payload; the unique `(partner_code, message_id)`
  constraint is the dedupe source of truth and currently surfaces as
  `DataIntegrityViolationException` (M7 maps it to a duplicate response).
- **Idempotency:** `IdempotencyService.evaluate(partner, key, hash)` returns
  `(replay=false, null)` when new, `(replay=true, record)` for a same-hash
  replay, and throws `DUPLICATE_REQUEST` (409) for a different hash.
  `remember(...)` stores the first delivery or returns the existing record for
  the same hash; a different hash also throws `DUPLICATE_REQUEST`.
  `PayloadHash.sha256Hex` is shared with HMAC signing so both layers hash raw
  bytes identically.
- **Correlation:** `CorrelationIdFilter` is registered by
  `IntegrationPersistenceConfig` only when the feature flag is true, ordered
  `Ordered.HIGHEST_PRECEDENCE + 10`: it validates/normalizes an incoming UUID
  header or generates one, sets MDC `correlationId`, request attribute and
  `X-Correlation-Id` response header, and restores the previous MDC in
  `finally`. The partner envelope filter also sets MDC from the signed
  envelope's `correlationId` for downstream processing and restores it.
- **Transactions/Clock:** service methods are `@Transactional` (reads use
  `readOnly = true`) and receive a UTC `Clock` bean from `IntegrationConfig`
  (`@ConditionalOnMissingBean(Clock.class)`); timestamps are passed from the
  services/clock, never `Instant.now()` in entities. Entities are mapped even
  when the feature flag is off, but services/config/correlation filter are
  absent and no integration row is read or written.

## Rejected alternatives

- **Dedupe in application memory.** Lost on restart, not shared across
  instances.
- **"Exactly once" assumed from the queue.** Not a property SQS provides to
  consumers.
- **Delete SQS message before MS acknowledges.** Loses the result on MS crash.
- **Status as free-text column updated ad hoc.** Illegal transitions and
  double-apply become impossible to reason about.

## Consequences

- Redis is not required for v1; PostgreSQL unique constraints are the source of
  idempotency truth. Redis/rate limiting can be added later.
- Duplicate callbacks are expected, cheap, and return the stored snapshot.
- Replay tooling (M9) is safe to run because the same guards apply; because
  `DEAD_LETTERED` is terminal in the M4 state machine, replaying a dead letter
  must explicitly decide the allowed transition (for example a fresh attempt
  with the same idempotency key) when M9 implements it.
- The M4 services are persistence primitives: no production endpoint calls them
  yet, so duplicate-message constraint exceptions and idempotency replay
  responses are wired into HTTP in M5/M7.
