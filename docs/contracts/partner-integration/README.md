# Partner Integration Contracts (v1.0)

Machine-readable contract for the partner integration described in
[`../../architecture/PARTNER_INTEGRATION.md`](../../architecture/PARTNER_INTEGRATION.md).
M0 deliverable: schemas, valid/invalid fixtures and a validation tool. The
Java validator (M1) mirrors these schemas and runs all 17 fixtures in tests;
M3 HMAC auth and M4 persistence use the same envelope/error contract.

## Layout

```
docs/contracts/partner-integration/
├── schemas/
│   ├── envelope.v1.schema.json              shared envelope (header + metadata + payload)
│   ├── claim-survey-request.v1.schema.json  CLAIM.SURVEY.REQUEST 1.0 (MS -> partner)
│   ├── claim-survey-result.v1.schema.json   CLAIM.SURVEY.RESULT 1.0  (partner -> SQS -> MS)
│   └── error-response.v1.schema.json        standard error body + stable error codes
├── fixtures/
│   ├── manifest.json                        fixture -> schema, expected valid/invalid, taxonomy code
│   ├── valid/   4 fixtures
│   └── invalid/ 13 fixtures
├── validate_fixtures.py                     validation tool
└── README.md
```

## Validate

```bash
cd docs/contracts/partner-integration
pip install jsonschema          # once; tested with jsonschema 4.26
python validate_fixtures.py
```

The script loads every schema into a referencing `Registry` by its `$id`, so
the relative `$ref` between message schemas and `envelope.v1.schema.json`
resolves without network access. It checks that every fixture's valid/invalid
outcome matches `manifest.json` and that no fixture file is left unlisted.
It also verifies all declared schemas parse as JSON Schema 2020-12.

## Rules the schemas encode

- Envelope: see `docs/architecture/adr/0001-envelope-and-versioning.md`.
  Unknown fields are rejected at every level in v1.
- Identifiers: UUIDs are lowercase v1–v8 with RFC 4122 variant; timestamps are
  UTC with a trailing `Z`. See ADR-0002.
- Signing data (`X-Partner-Key-Id`, `X-Partner-Timestamp`,
  `X-Partner-Signature`) is **not** in the JSON body; it travels as HTTP headers
  or SQS message attributes. See ADR-0003.
- Amounts are decimal strings with two fraction digits plus an ISO-4217
  currency, never JSON numbers.
- `CLAIM.SURVEY.RESULT` requires `causationId` (the originating request's
  `messageId`) and a service actor (`XBANK:CALLBACK`). When `surveyStatus` is
  `COMPLETED`, `surveyedAt`, `surveyor` and `assessment` are required; when
  `FAILED`, `failureReason` is required and `assessment` must be absent.

## Manifest `errorCode`

The manifest records the **business error code** the implementation must map a
bad input to (M1 tests will assert this). JSON Schema validation itself only
answers valid/invalid; mapping a schema violation to
`INVALID_ENVELOPE` / `PAYLOAD_INVALID` / `UNKNOWN_MESSAGE_TYPE` /
`UNSUPPORTED_SCHEMA_VERSION` is the job of the validation layer built in M1.

The payload fields for `CLAIM.SURVEY.*` are a **reference profile** chosen to
make the contract testable before the partner's real specification arrives. The
envelope, identifiers, error taxonomy and state machine are the stable parts.
