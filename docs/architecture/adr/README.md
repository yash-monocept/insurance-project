# Architecture Decision Records — Partner Integration

One file per decision. Each records the context, the decision, what was rejected
and why, and what would make us revisit it.

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-envelope-and-versioning.md) | Request/response envelope shape and versioning | Accepted (pending partner sign-off) |
| [0002](0002-identifier-semantics.md) | `correlationId`, `messageId`, `causationId`, `idempotencyKey` | Accepted |
| [0003](0003-partner-authentication-and-identity.md) | Partner authentication, identity authority, replay protection | Accepted (pending partner sign-off) |
| [0004](0004-sync-submit-async-callback.md) | Synchronous submit, asynchronous callback through SQS + Lambda | Accepted (pending partner sign-off) |
| [0005](0005-queue-topology-and-delivery.md) | SQS topology, redrive, DLQ, Lambda event source settings | Accepted |
| [0006](0006-idempotency-and-state-machine.md) | Idempotency keys, delivery semantics, integration state machine | Accepted |
| [0007](0007-hosting-and-module-boundary.md) | Where the code lives; monolith module + thin Lambda | Accepted |

"Pending partner sign-off" means the decision is ours to propose and build
against, but X Bank's contract can still change it. Everything is isolated so a
change here does not leak into existing domain modules.

The full contract and module roadmap live in
[`../PARTNER_INTEGRATION.md`](../PARTNER_INTEGRATION.md). Machine-readable
schemas and fixtures live in
[`../../contracts/partner-integration/`](../../contracts/partner-integration/).
