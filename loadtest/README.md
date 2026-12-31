# Partner Integration Load Test (M12)

`partner-integration.k6.js` drives the M5–M10 async flow under load:

1. `POST /api/auth/login` once per VU setup to get an admin JWT.
2. Each iteration sends a fresh `CLAIM.SURVEY.REQUEST` envelope to
   `POST /api/integration/claim-surveys` (unique `messageId`, `correlationId`
   and `idempotencyKey`).
3. On `202`, polls `GET /api/integration/requests/{correlationId}` with
   exponential backoff until a terminal status (`COMPLETED`, `FAILED`,
   `TIMED_OUT`) or `POLLS` is reached.

## Prerequisites

- [k6](https://k6.io/docs/get-started/installation/) installed locally.
- Backend running with the integration flag enabled:
  `INTEGRATION_ENABLED=true`, `XBANK_ACTIVE_KEY_SECRET` and Lambda credentials
  set (see `.env.example`), and PostgreSQL (or H2 for a local run).
- WireMock (or a real X Bank stub) serving `POST /api/claim-surveys` with
  `202 {"partnerReference":"..."}`; the seed points X Bank at
  `http://localhost:8090`.

## Run

```bash
k6 run loadtest/partner-integration.k6.js
```

With overrides:

```bash
k6 run \
  -e BASE_URL=http://localhost:8080 \
  -e VUS=10 -e DURATION=60s -e RAMP_UP=15s \
  -e POLLS=4 -e POLL_BASE_MS=250 -e POLL_MAX_MS=4000 \
  loadtest/partner-integration.k6.js
```

## Environment variables

| Variable | Default | Purpose |
|---|---|---|
| `BASE_URL` | `http://localhost:8080` | Backend origin (no `/api` suffix) |
| `ADMIN_IDENTIFIER` | `admin@insurance.com` | Admin email or mobile for login |
| `ADMIN_PASSWORD` | `Admin@123` | Admin password (demo seed value) |
| `PARTNER` | `XBANK` | Envelope `target` / `metadata.company` |
| `VUS` | `5` | Peak virtual users |
| `RAMP_UP` | `10s` | Ramp-up stage duration |
| `DURATION` | `30s` | Steady-state stage duration |
| `POLLS` | `3` | Max status polls per submitted request |
| `POLL_BASE_MS` | `250` | Initial poll delay, doubled per poll |
| `POLL_MAX_MS` | `4000` | Poll delay cap |

## Thresholds

| Metric | Threshold |
|---|---|
| `http_req_failed` | < 1% |
| `http_req_duration{endpoint:submit}` | p95 < 2000 ms |
| `http_req_duration{endpoint:status}` | p95 < 500 ms |
| `checks` | > 99% |
| `integration_submit_error_rate` | < 1% |

## Local verification status

`k6` is not installed in the development environment, so this script was
syntax-checked with Node (`node --check` on an `.mjs` copy) and has not been
executed against a running backend. It is intentionally not part of CI; run it
against a staging environment with a stubbed partner before rollout.
