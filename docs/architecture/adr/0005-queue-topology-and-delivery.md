# ADR-0005: Queue topology, delivery and DLQ

- **Status:** Accepted
- **Date:** 2026-12-30
- **Modules:** M0 (contract), M6 (infrastructure), M8 (consumer)

## Context

The sketch shows "AWS SQS/DLQ", "SQS: 1", the partner putting responses into the
queue, and Lambda pulling from it. Queues have no built-in exactly-once
delivery to consumers, and a message that always fails must not retry forever.

## Decision

**Topology (v1).**

- One standard (non-FIFO) callback queue `partner-callbacks` and one dead-letter
  queue `partner-callbacks-dlq`. Messages carry `partnerCode`, `messageType`
  and `correlationId` as SQS message attributes (and inside the envelope).
- Redrive policy: `maxReceiveCount = 3`. After 3 failed receives SQS moves the
  message to the DLQ.
- DLQ retention 14 days; main queue retention 4 days.
- Queue policy allows only the partner's AWS principal `sqs:SendMessage` (with
  `aws:SourceArn`/account conditions) and the Lambda execution role
  `ReceiveMessage`/`DeleteMessage`/`GetQueueAttributes`. No public access, SSE
  enabled with an AWS-managed or CMK key.
- If per-claim ordering ever becomes a requirement, switch to a FIFO queue with
  `MessageGroupId = correlationId`; the envelope does not change. Not needed
  for a single survey result per request.

**Consumer settings (Lambda event source mapping, M8).**

| Setting | Value | Why |
|---|---|---|
| Batch size | 10 | amortises invocation cost |
| Max batching window | 5s | keeps latency low for low volume |
| `ReportBatchItemFailures` | on | one poison message must not fail the other 9 |
| Visibility timeout | 60s | > Lambda timeout (30s) so a slow run is not double-delivered |
| Lambda timeout | 30s | internal HTTP call has shorter timeouts |
| Reserved concurrency | capped (start at 5) | protects MS and controls cost |
| Long polling | 20s wait | fewer empty receives |

**Failure handling.**

- Lambda returns `itemIdentifier` for each message that failed; successes are
  deleted. Transient MS errors (timeout, 5xx) are retried by SQS.
- Deterministic errors (signature invalid, unknown schema version, malformed
  JSON, unknown partner) are **not** retried in Lambda: they are logged and
  allowed to exhaust `maxReceiveCount` into the DLQ. MS also persists a rejected
  message record when it can (M7) so the DLQ is not the only evidence.
- DLQ alarm: CloudWatch alarm when `ApproximateNumberOfMessagesVisible >= 1`
  (M11). Replay is manual and deliberate: after fixing the cause, an admin
  tool (M9) redrives selected messages, and idempotency makes replay safe.
- No automatic redrive from DLQ back to the main queue.

**Local development.** No AWS account is required: ElasticMQ or LocalStack
provides SQS locally behind the same queue names. Queue/policy/IAM definitions
are IaC in `infra/` (M6) and the app stays disabled by default
(`app.integration.enabled=false`), matching the SNS pattern.

## Rejected alternatives

- **No DLQ, infinite retries.** Poison messages loop forever and burn cost.
- **DLQ without alarm/replay.** A graveyard; failures go unnoticed.
- **FIFO from day one.** Extra cost and throughput ceiling with no ordering
  requirement yet; it is a configuration switch later.
- **MS consumer library instead of Lambda.** Simpler operations, but the sketch
  and the team chose Lambda; a Spring poller remains a documented fallback
  (ADR-0004).

## Consequences

- Partner needs an AWS account/principal and cross-account `SendMessage`
  permission on our queue; onboarding step documented.
- CloudWatch alarm and runbook are M11 deliverables; until then the DLQ must be
  checked manually during local tests.
