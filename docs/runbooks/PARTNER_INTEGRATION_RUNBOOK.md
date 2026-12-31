# Partner Integration Operations Runbook (M11)

Operational guide for the X Bank partner integration: what is monitored, what
each alarm means, how to inspect a stuck request, and how to recover safely.
All commands assume the integration is deployed with
`app.integration.enabled=true`.

## 1. Architecture at a glance

```
UI --POST /api/integration/claim-surveys--> MS --signed POST--> X Bank
                                              |
                                              +-- 202 partnerReference
                                              |   status = AWAITING_CALLBACK
                                              v
X Bank --SQS partner-callbacks--> Lambda bridge --signed/serviced--> MS
                                              /internal/integration/callbacks
                                              |
                                              v
                         COMPLETED | FAILED | TIMED_OUT (sweeper) | DEAD_LETTERED
```

- **Lambda bridge** verifies the partner HMAC signature from SQS message
  attributes, signs the call to MS with its service credential
  (`X-Lambda-Key-Id`, `X-Lambda-Timestamp`, `X-Lambda-Signature`), and retries
  transient failures. The service credential is verified fail-closed by
  `LambdaRequestVerifier`; a blank `LAMBDA_SERVICE_KEY_ID`/`_SECRET` rejects
  every internal callback.
- **MS** dedupes by `(partner_code, message_id)` and `(partner_code,
  idempotency_key)`, persists the raw message, applies the state machine with
  compare-and-set updates, and records every transition in
  `integration_status_history`.
- **Timeout sweeper** (`CallbackTimeoutSweeper`) runs every 5 minutes by
  default (`app.integration.sweeper.fixed-delay-ms`) and moves requests stuck
  in `AWAITING_CALLBACK` past their partner's `callbackTimeoutSeconds` (default
  1800s) to `TIMED_OUT`.
- **Admin recovery** re-submits failed, timed-out or dead-lettered requests
  through the normal submit pipeline with a fresh correlation/message id and
  idempotency key. The original request row is retained for audit.

## 2. Metrics and logs

### 2.1 Actuator endpoints and access

| Endpoint | Access | Purpose |
|---|---|---|
| `GET /actuator/health` | Public | Liveness/readiness probe (`status: UP`) |
| `GET /actuator/health/**` | Public | Component health groups (details hidden unless authorized) |
| `GET /actuator/metrics` | `ADMIN` JWT | Metric browser |
| `GET /actuator/prometheus` | `ADMIN` JWT | Prometheus scrape |

`/actuator/**` other than health requires `ROLE_ADMIN`; unauthenticated calls
return `401`, other roles `403`.

### 2.2 Integration metrics (`integration.*`)

All metric names are defined in `IntegrationMetrics` and are stable for
dashboards/alerts:

| Metric | Type | Tags | Meaning |
|---|---|---|---|
| `integration.submit.requests` | Counter | `partner`, `outcome` (`success`/`error`) | Outbound submit attempts (including idempotent replays and retries) |
| `integration.submit.duration` | Timer | `partner`, `outcome` | End-to-end submit latency |
| `integration.callback.requests` | Counter | `partner`, `outcome` | Inbound callback handling outcomes |
| `integration.callback.duration` | Timer | `partner`, `outcome` | Callback handling latency |
| `integration.timeouts` | Counter | `partner` | Requests transitioned `AWAITING_CALLBACK -> TIMED_OUT` by the sweeper |
| `integration.recovery.requests` | Counter | `partner`, `outcome` | Admin retry / DLQ replay attempts |
| `integration.errors` | Counter | `operation` (`submit`/`callback`/`timeout`/`recovery`), `partner`, `error_code` | Failures mapped to contract error codes (`PARTNER_UNAVAILABLE`, `TIMEOUT_EXCEEDED`, `INTERNAL_ERROR`, ...) |

`success`/`error` outcomes are low-cardinality tags; never add `correlationId`
as a metric tag (use logs instead).

Useful PromQL examples:

```promql
# Submit error ratio over 5 minutes
sum(rate(integration_submit_requests_total{outcome="error"}[5m]))
/
sum(rate(integration_submit_requests_total[5m]))

# p95 submit latency
histogram_quantile(0.95,
  sum by (le, partner) (rate(integration_submit_duration_seconds_bucket[5m])))

# Callback timeouts in the last 15 minutes
increase(integration_timeouts_total[15m])

# Errors by contract code
sum by (partner, operation, error_code) (increase(integration_errors_total[5m]))
```

### 2.3 Structured logs and correlation ids

Every request passes through `CorrelationIdFilter`, which validates or
generates a UUID `X-Correlation-Id`, stores it in MDC under `correlationId`,
echoes it on the response, and clears MDC in `finally`. The console log pattern
includes `[correlationId=%X{correlationId:-}]` so every application log line is
searchable by correlation id.

Integration log events (key=value for CloudWatch metric filters):

- `event=integration_submit_completed correlationId=... partnerCode=... status=... partnerReference=... durationMs=...`
- `event=integration_submit_failed correlationId=... partnerCode=... errorCode=... durationMs=... message=...`
- `event=integration_callback_completed correlationId=... partnerCode=... status=... httpStatus=... durationMs=...`
- `event=integration_callback_failed correlationId=... partnerCode=... errorCode=... durationMs=... message=...`
- `event=integration_timeout correlationId=... partnerCode=... timeoutSeconds=...`
- `event=integration_timeout_failed correlationId=... partnerCode=... error=...`
- `event=integration_recovery_completed correlationId=... originalCorrelationId=... partnerCode=... status=... partnerReference=... durationMs=...`
- `event=integration_recovery_failed originalCorrelationId=... partnerCode=... errorCode=... durationMs=... message=...`

To trace one request end-to-end:

```bash
# Find the request row (correlation id is in the submit response and UI URL)
# then search logs by correlationId in CloudWatch Logs Insights:
fields @timestamp, @message
| filter @message like /<correlation-id>/
| sort @timestamp asc
```

## 3. Alarms and first response

Terraform provisions a single SNS topic (`partner-integration-alerts`) and
three CloudWatch alarms in `infra/terraform/monitoring.tf`:

| Alarm | Condition | Severity | Meaning |
|---|---|---|---|
| `partner-callbacks-dlq-not-empty` | SQS `ApproximateNumberOfMessagesVisible >= 1` for 1 min | Page | A callback message exhausted retries and is parked in the DLQ |
| `partner-integration-callback-timeouts` | CloudWatch metric `InsuranceMS/PartnerIntegration` `IntegrationTimeouts >= 1` in 5 min (from `event=integration_timeout`) | Page | At least one request was waiting past its partner callback timeout |
| `partner-integration-submit-failures` | `IntegrationSubmitFailures >= 5` in 5 min (from `event=integration_submit_failed`) | Ticket | Burst of failed outbound submits |

> Notes: the timeout and submit-failure alarms read CloudWatch log metric
> filters attached to `var.log_group_name`. Ensure the application log group
> matches that variable. If no log group is configured, only the SQS alarm
> fires; Prometheus alerting on the Micrometer metrics above is recommended as
> a second path.

### 3.1 DLQ depth >= 1

1. **Acknowledge** the alarm and check whether it is a single poison message or
   a burst (SQS `ApproximateNumberOfMessagesVisible` history).
2. **Inspect the Lambda bridge** logs in CloudWatch for the affected batch.
   Look for:
   - bad signature / unknown key id -> partner key rotation mismatch;
   - `TIMESTAMP_SKEW`/`REPLAY_DETECTED` -> clock drift or duplicate delivery;
   - `400 INVALID_ENVELOPE`/`PAYLOAD_INVALID` -> partner sent an invalid
     payload (coord with partner, do not replay blindly);
   - `5xx`/timeouts -> MS or network outage (replay after recovery).
3. **Find the matching request** in MS:
   - Look up by `correlationId` / `messageId` from the SQS message attributes
     or Lambda log.
   - Check `integration_message` for rejection records, and
     `integration_request` for `AWAITING_CALLBACK` / `DEAD_LETTERED` /
     `FAILED`.
   - If MS recorded `DEAD_LETTERED`, it appears in `GET /api/admin/integration/dlq`.
4. **Fix the root cause** (partner config/key, Lambda credential, MS outage,
   schema issue) before replaying. Replaying before the fix re-fills the DLQ.
5. **Replay**:
   - If the message is still in the DLQ and the Lambda fix is deployed, use the
     SQS console/CLI `StartMessageMoveTask` to redrive from the DLQ back to the
     main queue (or send a copy of the message after confirming idempotency).
   - If MS has a dead-lettered request row, call admin replay (see 5.2) instead;
     it re-submits a fresh request through the normal pipeline.
   - Message-level idempotency means a duplicate callback is reported as
     `DUPLICATE` without re-applying state; replaying is safe after a fix.
6. **Verify** the request reaches a terminal state (`COMPLETED`) and the DLQ
   depth returns to 0. Acknowledge/close the alarm.

### 3.2 Callback timeout alarm

1. Confirm `integration_timeouts_total` increased and identify the partner and
   correlation ids from `event=integration_timeout` logs.
2. Check whether the partner is actually sending callbacks:
   - SQS main queue `NumberOfMessagesSent` / Lambda invocations / Lambda errors
     in CloudWatch;
   - MS `integration.callback.requests` increasing (or stuck at zero);
   - partner status page / agreed contact channel.
3. For timed-out requests (`status=TIMED_OUT`):
   - If the partner confirms the callback was never sent, use admin retry after
     confirming the partner is healthy (`POST /api/admin/integration/retry/{correlationId}`).
   - If the callback arrives late, MS responds with `PAYLOAD_INVALID` or
     rejects the transition (`AWAITING_CALLBACK` expected); the request stays
     `TIMED_OUT` and the original row remains for audit. Do not hand-edit
     status in the database; use admin retry to create a fresh request.
4. If many requests are timing out, check `X-Lambda-Key-Id/Secret` drift
   between Lambda environment and MS (`LAMBDA_SERVICE_KEY_ID`,
   `LAMBDA_SERVICE_SECRET`) and `XBANK_ACTIVE_KEY_SECRET`/`XBANK_NEXT_KEY_*`.
5. If the outage is sustained and you must stop new submissions for one
   partner, disable that partner (see section 6) and schedule recovery after
   the partner is healthy.

### 3.3 Submit failure burst alarm

1. Review `event=integration_submit_failed` logs grouped by `errorCode`:
   - `PARTNER_UNAVAILABLE` / `TIMEOUT_EXCEEDED` -> partner outage or network
     issue; check WireMock only in local/test, check partner status in prod.
   - `PAYLOAD_INVALID` / `DUPLICATE_REQUEST` -> partner contract mismatch or
     idempotency conflicts; inspect the partner response body in logs/partner
     contact.
   - `IDENTITY_MISMATCH` / `UNKNOWN_PARTNER` / `SIGNATURE_INVALID` -> config
     or credential drift.
2. Failed requests are persisted as `FAILED` and listed by
   `GET /api/admin/integration/dlq`. After the root cause is fixed, retry the
   affected requests individually (or script the list) with admin retry.
3. Failed idempotency keys remember the failure snapshot for the configured
   expiration (`app.integration.resilience.idempotency-expiration-days`,
   default 30 days). A UI retry with the **same** idempotency key replays the
   stored failure; admin retry uses a fresh `retry-<uuid>` key and is the
   correct recovery path.

## 4. Inspecting and recovering a request (admin API)

All admin calls require `Authorization: Bearer <ADMIN JWT>` and return the
standard `ApiResponse` wrapper.

| Action | Endpoint |
|---|---|
| Status + timeline | `GET /api/integration/requests/{correlationId}` (ADMIN/AGENT or owning CUSTOMER) |
| List failed/timed-out/dead-lettered | `GET /api/admin/integration/dlq` |
| Retry a `FAILED`/`TIMED_OUT`/`DEAD_LETTERED` request | `POST /api/admin/integration/retry/{correlationId}` |
| Replay a dead-lettered request | `POST /api/admin/integration/dlq/replay/{correlationId}` |

Example:

```bash
TOKEN=$(curl -s -X POST "$MS/auth/login" -H 'Content-Type: application/json' \
  -d '{"email":"admin@insurance.com","password":"<admin-password>"}' \
  | jq -r '.data.token')

# List DLQ / failed / timed-out requests
curl -s "$MS/api/admin/integration/dlq" -H "Authorization: Bearer $TOKEN" | jq

# Retry one request (creates a NEW correlationId; inspect the response)
curl -s -X POST "$MS/api/admin/integration/retry/$CORRELATION_ID" \
  -H "Authorization: Bearer $TOKEN" | jq

# Status and timeline of a request
curl -s "$MS/api/integration/requests/$CORRELATION_ID" \
  -H "Authorization: Bearer $TOKEN" | jq
```

What retry/replay does:

- Validates the original is `FAILED`, `TIMED_OUT`, or `DEAD_LETTERED`.
- Rebuilds a valid `CLAIM.SURVEY.REQUEST` envelope from the stored payload:
  new `correlationId`, new `messageId`, fresh timestamp, source
  `INSURANCE_MS`, a new `retry-<uuid>` idempotency key, preserved metadata
  source/company and original actor (falls back to the current admin if the
  original user no longer exists).
- Calls the partner through the normal submit service, so the partner is
  actually called again and the new request has its own status history,
  idempotency row, metrics and logs. The original request row is unchanged for
  audit.

Cleanup: if a request failed because of a bad payload, retrying repeats the
same payload; fix the source data and submit a fresh request from the UI/API
instead.

## 5. Configuration and secret checks

| Setting | Purpose | Failure symptom |
|---|---|---|
| `app.integration.enabled` | Global feature flag (default `false`; all integration beans/endpoints/sweepers absent when off) | 401/404 on integration endpoints |
| `app.integration.partners[n].enabled` | Per-partner rollout flag; disabled partners are rejected as `UNKNOWN_PARTNER` (401) and not called | one partner disabled while others work |
| `XBANK_ACTIVE_KEY_SECRET`, `XBANK_NEXT_KEY_SECRET` | Partner HMAC secrets (never stored in DB; blank is invalid for live traffic) | outbound `SIGNATURE_INVALID` at partner; inbound `PARTNER_UNAVAILABLE`/401 |
| `LAMBDA_SERVICE_KEY_ID`, `LAMBDA_SERVICE_SECRET` | Shared Lambda -> MS service credential | internal callbacks rejected `SIGNATURE_INVALID`; DLQ fills |
| `app.integration.lambda.key-id/secret` | MS side of the Lambda credential (fail-closed when blank) | all `/internal/integration/**` rejected |
| `app.integration.partners[n].callback-timeout-seconds` | Per-partner callback timeout used by the sweeper (default 1800) | premature `TIMED_OUT` or long waits |
| `app.integration.sweeper.fixed-delay-ms` / `initial-delay-ms` | Sweeper cadence (default 5 min / 1 min) | timeouts not detected promptly |
| `app.integration.resilience.*` | Connect/read timeouts, retry backoff/jitter, idempotency TTL | slow submits/retry storms |

Secrets are never written to `partner` table rows or application logs; the
`IntegrationProperties`/`PartnerDefinition` `toString()` masks secret values.
Rotate the Lambda service credential by deploying the new value to Lambda and
MS together (brief overlap is not supported because only one key id/secret is
configured; schedule during low traffic).

## 6. Disabling one partner (safe rollback)

For a per-partner incident (for example X Bank asks to pause traffic):

1. Set `app.integration.partners[0].enabled=false` (or the partner's
   `enabled` flag in environment/config) and restart MS. Existing
   `AWAITING_CALLBACK` requests still time out via the sweeper.
2. Confirm outbound submits for that partner now fail fast with
   `UNKNOWN_PARTNER` (401) before any partner call.
3. Inbound callbacks are rejected because `PartnerRegistry` no longer enables
   the partner (the partner is not seeded/enabled); messages will retry and
   land in the DLQ if the partner keeps sending — coordinate with the partner
   or drain after re-enabling.
4. Re-enable by setting the flag back to `true`; the seeder updates the partner
   row on startup.

To disable the whole integration, set `app.integration.enabled=false`
(integration controllers, beans, scheduler and actuator integration metrics are
all absent). This is the fastest global rollback.

## 7. Escalation and evidence to collect

When escalating, attach:

- alarm name, time window, and SQS queue metrics / DLQ depth;
- affected correlation ids and their `integration_status_history` timeline
  (via `GET /api/integration/requests/{id}`);
- relevant `event=integration_*` log lines (correlation ids + error codes);
- Lambda request id, batch item failures, and whether MS returned 4xx/5xx;
- recent config/secret/partner changes.

If the database or MS is unavailable, prioritize restoring MS, then redrive the
DLQ after the fix using the steps in 3.1.
