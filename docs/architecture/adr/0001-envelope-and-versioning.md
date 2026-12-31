# ADR-0001: Partner request envelope and versioning

- **Status:** Accepted (pending partner sign-off)
- **Date:** 2026-12-30
- **Module:** M0 (contract), implemented in M1

## Context

The sketch (`Header{}` / `request { metadata { source, corecationid }, payload {} }` /
`company: user`) is the seed. It has no version, no message identity, no
idempotency key and no timestamp, and two places (`header` and
`request.metadata`) that could hold the same kind of data. Without those, neither
side can tell a retry from a new request, an old schema from a new one, or one
business transaction from another.

## Decision

Every message exchanged with the partner uses one envelope with two top-level
members:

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
    "payload": {}
  }
}
```

The split is strict:

- `header` is **transport/protocol** data. It has the same shape for every
  message type, is owned by the contract and changes only through a new
  `schemaVersion`.
- `request.metadata` is **business context**: who originated the action, on
  behalf of which partner company, through which channel.
- `request.payload` is **message-type specific** and owned by the message
  schema.

`header.source` is the *sending system* (a partner code, or `INSURANCE_MS`).
`request.metadata.source` is the *originating channel* (`CUSTOMER_PORTAL`,
`AGENT_PORTAL`, `ADMIN_PORTAL`, `XBANK_CALLBACK`). They are different things; the
names are kept because the sketch used them.

**Versioning.** `schemaVersion` is `MAJOR.MINOR`. Within a major version
changes are additive only: new optional fields, new enum values only where the
consumer is documented to tolerate them, clarifications. Removing a field,
changing a type, tightening validation or changing meaning requires a new major
version, and the sender and receiver support both majors in parallel during a
migration window. Each partner integration pins the version it is on in partner
config (M2), so one partner's upgrade never forces another's.

**Unknown fields.** v1 schemas use `additionalProperties: false` at every level.
A typo or a field from another version fails fast and is named in the error
details. The tradeoff is that adding a field is a coordinated minor-version
change; that is acceptable for a small number of contracted partners and is
revisited if the partner count grows.

**Signing data stays out of the body.** Signatures, key IDs and timestamps used
for authentication travel as HTTP headers (REST) or SQS message attributes
(callback path). The signed bytes are the HTTP body / SQS body exactly as sent,
so there is no JSON canonicalisation step to get wrong across languages. See
ADR-0003.

## Rejected alternatives

- **Flat body (`{ source, payload }`).** Leaves nowhere to put protocol-level
  evolution and mixes transport and business fields.
- **Signature inside `header`.** Makes the signature sign itself; requires
  canonical JSON (RFC 8785) on both sides and breaks with whitespace or key-order
  differences.
- **One schema per partner with no shared envelope.** Every partner would
  re-invent correlation and idempotency.

## Consequences

- The envelope is testable on its own (JSON Schema + fixtures in
  `docs/contracts/partner-integration/`).
- M1 implements these records, the JSON-tree validator and Bean Validation on
  top; the JSON Schemas remain the cross-language source of truth and are
  exercised by the fixture tests.
- Revisit strict `additionalProperties` if a partner needs tolerant readers.

## Revisit when

- A partner cannot implement JSON Schema-validated strict readers.
- We need an envelope feature that cannot be added in a minor version.
