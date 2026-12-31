# System Architecture

## Current Architecture (Modular Monolith)

The Insurance Policy and Claim Management System is implemented as a **modular monolith** — a single deployable backend with clearly separated business modules, plus a React SPA frontend.

### Backend Layers

```
Controller Layer   →  REST endpoints, input validation, DTO mapping
Service Layer      →  Business rules, lifecycle enforcement, transactions
Repository Layer   →  JPA data access (Spring Data JPA)
Entity Layer       →  JPA entities (9 business entities + partner registry + 4 integration persistence entities)
DTO Layer          →  Request/response DTOs (entities never exposed)
Security Layer     →  Spring Security, JWT, BCrypt, role-based access (+ flag-gated partner HMAC chain)
Exception Layer    →  @RestControllerAdvice centralized handling
Config Layer       →  OpenAPI/Swagger, CORS
```

### Modules
- `authentication` — Register, login, JWT
- `user` — Admin/user management, agent creation, activation/deactivation
- `customer` — Customer profiles
- `product` — Insurance products (Health, Motor, Life, Travel)
- `plan` — Policy plans under products
- `policy` — Policies (purchase, issue, cancel, lifecycle)
- `payment` — Simulated premium payments
- `claim` — Claims (submit, review, recommend, decide)
- `history` — Claim status history
- `dashboard` — Analytics and summary data
- `integration` - Partner integration (M0-M12 complete): envelope records and
  validation, partner registry/config with fail-fast startup validation,
  HMAC/timestamp/replay/identity filter chain plus Lambda service credential
  verification, bounded request bodies, persistence entities/services and
  correlation MDC filter, outbound partner client with retry/circuit
  breaker/bulkhead, submit/callback/status/admin recovery endpoints, ACL
  mapper, Micrometer metrics and structured logs; off by default
  (`app.integration.enabled=false`), with a per-partner enable flag. Lambda
  bridge and AWS messaging/alarms live under `infra/`.

### Frontend Architecture

React SPA with:
- `pages/Landing.tsx` — Public marketing landing page at `/` (anonymous visitors)
- `pages/{admin,agent,customer,auth}` — Role-based pages
- `pages/shared` — Shared detail views (claims, policies) used by admin and agent
- `components/ui` — shadcn/ui primitives (Radix)
- `components/layouts` - Sidebar, TopNav
- `components/integration` - Claim survey submit panel, status badge, timeline
- `hooks/useIntegrationStatus` - Polling with exponential backoff
- `pages/admin/IntegrationDlq.tsx` - Admin DLQ list/retry/replay view
- `lib/integration.ts` - Envelope builder and status helpers
- `services/api.ts` - Axios layer with JWT interceptor
- `context/AuthContext` - Auth state (token, user, login, logout)
- `types` - TypeScript interfaces matching backend DTOs

### Security
- JWT authentication (Bearer token)
- Role-based authorization (@PreAuthorize / security config)
- BCrypt password hashing
- CORS configured for frontend origin
- Backend enforces all permissions (frontend route guards are secondary)
- Partner integration (flag-gated): separate HMAC-SHA256 partner chain with
  300 s timestamp window and replay guard, Lambda service credential on
  `/internal/integration/**`, 64 KiB default request body limit, secret
  masking and startup validation; health public, other actuator endpoints
  ADMIN-only. Details in `docs/security/PARTNER_INTEGRATION_SECURITY_REVIEW.md`.

### Data Flow

Client (React) → Axios (with JWT) → Spring Controller → Service (business rules) → JPA Repository → PostgreSQL

### Deployment

- Runs locally without Docker/Kubernetes.
- Backend: `java -jar` on port 8080.
- Frontend: Vite dev server on port 5173 (proxies `/api` to backend).

## Future Architecture (Not Implemented)

External partner clients (Axis Bank, YBL Bank) would connect via a future **Integration Layer** (API Gateway, partner auth, orchestration) which then calls the core Insurance Application REST APIs. See `docs/future-scope/FUTURE_MICROSERVICES_INTEGRATION.md`.

**Partner integration (M0-M12 complete, feature off by default):** the X Bank / motor partner flow (UI -> MS -> partner, async result via SQS + DLQ + Lambda -> MS) has an agreed envelope, ADRs and JSON Schema fixtures in [`PARTNER_INTEGRATION.md`](PARTNER_INTEGRATION.md), [`adr/`](adr/README.md) and [`../contracts/partner-integration/`](../contracts/partner-integration/). M1-M12 are implemented under `com.insurance.insurancemgmt.integration`, `frontend/src`, and `infra/`: M1-M4 (envelope/validation, partner registry, auth/trust chain, persistence/correlation), M5-M7 (outbound partner client with retry/circuit breaker/bulkhead, submit endpoint, callback ingress), M8 (Lambda callback bridge with SQS event source, HMAC verification, partial batch failure), M9 (timeout sweeper, status query endpoint, admin retry/DLQ replay), M10 (submit/pending UI, backoff polling, status badge/timeline, admin DLQ page), M11 (Micrometer metrics, structured correlation logs, CloudWatch alarms, runbook), M12 (CI contract/backend/Lambda/frontend jobs, k6 load script, security review, per-partner rollout flag, request body limit, startup validation). With `app.integration.enabled=false` (default), all integration beans and endpoints are absent/disabled; entities/repositories remain mapped but no partner or integration row is read or written and no partner is called.

## Diagram (Text)

```
      REACT FRONTEND (port 5173)
             |
             | HTTPS/JSON (JWT Bearer)
             v
      SPRING BOOT BACKEND (port 8080)
             |
   +---------+---------+---------+
   |         |         |         |
 Controller Service Repository ...
   |         |         |         |
   v         v         v         v
   POSTGRESQL DATABASE (insurance_db)
```
