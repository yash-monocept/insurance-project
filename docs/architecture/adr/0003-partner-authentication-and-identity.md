# ADR-0003: Partner authentication, identity authority and replay protection

- **Status:** Accepted (pending partner sign-off)
- **Date:** 2026-12-30
- **Modules:** M0 (contract), M3 (implementation)

## Context

The sketch lists three things MS must do before calling the partner: request
validation, valid request body checks, and auth. It also puts `company` and
`user` in the request body. A body field is not proof of identity: anyone who
can reach the endpoint can type `XBANK` into it. Separately, the partner's
callback does not come straight to MS — it lands in SQS and Lambda calls MS.
There are therefore two trust boundaries to define:

1. **UI → MS**: the existing user-facing REST API (JWT, unchanged).
2. **Partner ↔ MS**: MS → partner submit, and partner → SQS → Lambda → MS
   callback.

## Decision

**UI → MS.** Keep the existing stateless JWT authentication and role rules. New
integration endpoints sit behind the same filter chain and `@PreAuthorize`
rules; the caller's identity comes from the JWT, never from the body.

**Partner ↔ MS: HMAC-SHA256 request signing.** Every partner message (outbound
submit and inbound callback) carries:

| Where | Header (REST) / SQS attribute | Value |
|---|---|---|
| key id | `X-Partner-Key-Id` / `keyId` | partner key identifier, e.g. `xbank-2026-01` |
| timestamp | `X-Partner-Timestamp` / `timestamp` | ISO-8601 UTC at signing time |
| signature | `X-Partner-Signature` / `signature` | `v1=<hex>` |

```
signature = HMAC_SHA256(secret, timestamp + "\n" + lowercaseHex(SHA_256(rawBodyBytes)))
```

The raw body bytes are hashed exactly as sent. No canonical JSON is needed. The
same scheme works for REST headers and for SQS message attributes, so the
Lambda bridge verifies the partner's signature *before* calling MS, and MS
verifies the Lambda's own service credential on the internal callback. MS then
matches the partner `keyId` that Lambda reports as verified against the envelope.

- **Replay window:** reject `|now - timestamp| > 300s` → `TIMESTAMP_SKEW`.
- **Key rotation:** each partner may have an active key and a next key; `keyId`
  selects the secret. Retired keys are removed after the replay window.
- **Bad signature / unknown key:** `SIGNATURE_INVALID` (401), logged as a
  security event, body not persisted.
- **Replay of a previously accepted request:** the timestamp window rejects old
  messages, and the idempotency key (ADR-0006) makes any in-window duplicate
  return the stored result instead of re-applying it. A duplicate with a
  *different* payload hash under the same key is `409 DUPLICATE_REQUEST`.

**Identity authority.** `request.metadata.company` and `actor` are audit
assertions only:

- the partner is derived from the authenticated key (or SQS queue policy
  principal); `metadata.company` must equal that partner's code;
- for UI-originated calls the actor is derived from the JWT;
- for callbacks the actor is `{ "type": "SERVICE", "id": "XBANK:CALLBACK" }`;
- any mismatch → `IDENTITY_MISMATCH` (403).

**SQS access.** Partner writes to our callback queue through a cross-account
queue policy scoped to the partner's AWS principal and only `sqs:SendMessage`;
the queue is not public. The Lambda role can only receive/delete from that queue
and call MS's internal callback endpoint.

**Alternatives.** mTLS is preferred if X Bank can present a client
certificate; OAuth2 client credentials are acceptable if they insist. HMAC is
the default because it is the only one of the three that also protects the SQS
hop without extra infrastructure. The choice is per-partner config (M2) so a
different partner does not force a redesign.

## Implementation notes (M3)

- `PartnerSecurityConfig` (gated by `app.integration.enabled=true`) registers a
  stateless `SecurityFilterChain` ordered `@Order(1)` matching
  `/api/partner/**` and `/internal/integration/**` with `hasRole("PARTNER")`,
  CSRF/CORS/basic/form/logout/request-cache disabled. The JWT chain is
  untouched. The two partner filters are constructed inside the chain rather
  than exposed as `Filter` beans so Spring Boot does not auto-register them
  globally outside the matcher.
- `PartnerAuthenticationFilter` buffers raw bytes in
  `CachedBodyHttpServletRequest` (so downstream code can still read JSON) and
  calls `PartnerRequestVerifier` in a fixed order so errors are deterministic
  and secrets are never probed:
  1. **Key lookup** — `PartnerRegistry.resolveKey` resolves only an enabled
     partner's configured active/next key with a non-blank secret; missing,
     unknown, disabled, secret-less or ambiguous key ids all map to
     `UNKNOWN_PARTNER` (401).
  2. **Signature** — `PartnerHmacSigner` verifies `v1=<64 lowercase hex>` with
     `MessageDigest.isEqual`; missing timestamp/signature headers or mismatch
     map to `SIGNATURE_INVALID` (401).
  3. **Timestamp** — strict UTC pattern (trailing `Z`, optional 1–3 fractional
     digits) and `|now - timestamp| <= 300s`; malformed or out-of-window maps to
     `TIMESTAMP_SKEW` (401).
  4. **Replay** — `ReplayGuard.registerIfFresh` records `(keyId, signature)`
     only after all checks pass; an in-window duplicate maps to
     `REPLAY_DETECTED` (401). `InMemoryPartnerReplayGuard` is synchronized,
     bounded (50,000 entries), expires entries at `timestamp + window + 1s`,
     purges expired entries and evicts the soonest-expiring entry if full.
- On success the filter sets a `PartnerPrincipal(partnerCode, keyId, timestamp)`
  with `ROLE_PARTNER` and a request attribute, then `PartnerEnvelopeFilter`
  validates structure (`EnvelopeValidator`) followed by identity
  (`PartnerIdentityVerifier`: case-insensitive `metadata.company` equality and
  `SERVICE` actor id `<PARTNER_CODE>:CALLBACK`), returning
  `IDENTITY_MISMATCH` (403) on disagreement. It exposes the validated envelope
  as a request attribute and manages correlation MDC/response header for the
  downstream handoff, restoring previous MDC in `finally`.
- `PartnerErrorWriter` renders all partner-chain failures as
  `error-response.v1.schema.json` bodies (HTTP status from the error code,
  UTC millisecond timestamp, correlation id resolved exception → MDC →
  request attribute → request header). Authentication failures write
  immediately and never reach a controller or persistence code.
- The guard is deliberately in-memory for the single-instance v1 deployment
  (ADR-0006/0007); multi-instance deployments need a shared replay store.
  Blank key secrets fail closed at request time; startup validation of enabled
  partners' secrets remains a hardening item.

## Rejected alternatives

- **Static API key in a header.** No replay protection, no payload integrity,
  leaks in logs.
- **Trusting `company`/`actor` from the JSON body.** Trivially spoofable.
- **Network location as auth ("it came from inside the VPC").** Not identity.
- **Verifying the signature only in MS, not in Lambda.** Bad messages would
  occupy Lambda concurrency and retry until DLQ; failing fast at the edge is
  cheaper.

## Consequences

- Secrets are never committed and are never written to the `partner` table; they
  live in environment/secret storage and are resolved by `PartnerRegistry`
  (`secretFor` / `resolveKey`). Signing, verification, replay and identity
  checks are implemented in M3 and covered by unit and integration tests.
- M3 built the second `SecurityFilterChain` for `/api/partner/**` and
  `/internal/integration/**`; the existing JWT chain is not modified.
- The Lambda service credential for the internal callback path (a separate
  authentication mechanism alongside the verified partner identity attribute)
  is still M7/M8 work.
- Needs partner agreement on header names, HMAC string-to-sign, and key
  rotation. Listed as an open item in `PARTNER_INTEGRATION.md`.
