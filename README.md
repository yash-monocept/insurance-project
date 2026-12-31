# Insurance Policy and Claim Management System

A full-stack, modular monolithic Insurance Policy and Claim Management System with a Spring Boot backend and React frontend, built per the Software Requirements Specification (SRS).

## Overview

This system manages the complete lifecycle of insurance products, plans, customers, policies, premium payments, and claims. It supports three user roles (Admin, Agent, Customer) with JWT-based role-based access control.

The frontend includes a public marketing landing page at `/` (separate from the authenticated apps), and role-specific dashboards at `/admin`, `/agent`, and `/customer`.

**Architecture:** Modular monolith (backend) + React SPA (frontend). Partner integration (X Bank / motor survey reference flow) is complete through M0-M12: contract/envelope, partner registry/config, HMAC auth/trust filter chain, persistence/correlation, outbound client and submit/callback/status/admin endpoints, SQS/DLQ Terraform + Lambda callback bridge, async recovery, submit/pending UI with status polling, observability/alarms/runbook, and hardening (CI, load script, security review, per-partner rollout flag, request body limit, startup validation). It remains behind a disabled-by-default feature flag (`app.integration.enabled=false`). Other external partners (Axis Bank, YBL Bank, etc.) and microservices are documented as future scope only - NOT implemented.

## Technology Stack

### Backend
- Java 21, Spring Boot 3.3.5, Maven
- Spring Web, Spring Data JPA, Hibernate
- PostgreSQL 14+
- Spring Security + JWT (jjwt) + BCrypt
- Bean Validation
- Springdoc OpenAPI (Swagger)
- Centralized exception handling, structured logging (SLF4J/Logback)
- Lombok-free (explicit getters/setters for environment compatibility)

### Frontend
- React 18, TypeScript, Vite
- Tailwind CSS, shadcn/ui components (Radix primitives)
- React Router, Axios, TanStack Query
- React Hook Form + Zod validation
- Lucide React icons, Recharts charts, Sonner toasts

## Project Structure

```
insurance-claim-management software/
├── backend/                    # Spring Boot REST API
│   ├── pom.xml
│   ├── src/main/java/com/insurance/insurancemgmt/
│   │   ├── config/             # OpenAPI, CORS
│   │   ├── security/           # JWT, filter, user details, security config
│   │   ├── authentication/     # Register, login
│   │   ├── user/               # User & agent management
│   │   ├── customer/           # Customer profiles
│   │   ├── product/            # Insurance products
│   │   ├── plan/               # Policy plans
│   │   ├── policy/             # Policies (purchase, issue, cancel, expiry sweep)
│   │   ├── payment/            # Simulated premium payments
│   │   ├── claim/              # Claims (submit, review, recommend, decide)
│   │   ├── history/            # Claim status history
│   │   ├── dashboard/          # Dashboard analytics
│   │   ├── integration/        # Partner integration M1-M12 (envelope, config, security, persistence, client, web, metrics, recovery)
│   │   ├── common/             # DTOs, exceptions
│   │   └── InsuranceApplication.java
│   └── src/main/resources/
│       └── application.properties
├── frontend/                   # React SPA
│   ├── src/
│   │   ├── components/ui/      # shadcn/ui primitives
│   │   ├── components/layouts/ # Sidebar, TopNav
│   │   ├── pages/Landing.tsx   # Public marketing page at /
│   │   ├── pages/{admin,agent,customer,auth}/
│   │   ├── pages/shared/       # Role-aware claim/policy detail views
│   │   ├── services/api.ts     # Axios API layer
│   │   ├── context/AuthContext.tsx
│   │   ├── types/index.ts
│   │   └── main.tsx, App.tsx
│   ├── package.json
│   ├── tailwind.config.js
│   └── vite.config.ts
├── docs/
│   ├── architecture/           # system architecture, partner integration contract
│   │   └── adr/                # ADR-0001 … ADR-0007 (M0)
│   ├── contracts/              # partner integration JSON Schemas + fixtures + validator (M0)
│   ├── future-scope/
│   ├── SRS_COMPLIANCE.md
│   └── runbooks/              # partner integration runbook (M11)
│   └── security/              # partner integration security review (M12)
│   └── TESTING.md
├── loadtest/              # k6 partner-integration load profile + README (M12)
├── .github/
│   └── workflows/
│       └── ci.yml              # backend/Lambda/contracts/frontend CI (M12)
├── .env.example
├── PROJECT_PLAN.md
└── README.md
```

## Prerequisites

- **Java 21** (JDK 21)
- **Maven 3.x**
- **Node.js 18+** and **npm**
- **PostgreSQL 14+** running locally (default `postgres` / `postgres` in `application.properties`; override with environment variables)

> **Note:** PostgreSQL must be running before the backend starts. Create the database once with `createdb insurance_db` (PostgreSQL does **not** auto-create databases); the schema is applied automatically (`ddl-auto=update`).

## Database Setup

1. Install PostgreSQL 14+ locally.
2. Create the database once (PostgreSQL will not create it automatically): `createdb insurance_db` (or `CREATE DATABASE insurance_db;` in `psql`).
3. Set these as environment variables (or edit `backend/src/main/resources/application.properties`):
   - `SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/insurance_db`
   - `SPRING_DATASOURCE_USERNAME=your_postgres_user`
   - `SPRING_DATASOURCE_PASSWORD=your_postgres_password`
   - `JWT_SECRET=a-secure-random-secret-at-least-32-chars`
   - `CORS_ALLOWED_ORIGINS=http://localhost:5173`

The application uses `spring.jpa.hibernate.ddl-auto=update` so tables are created automatically on first startup.

## Demo Data

On startup, a `DatabaseSeeder` (CommandLineRunner) inserts demo users, products, plans, and customer profiles when they are missing. Seeding is idempotent, so restarting the backend does not duplicate data.

| Role | Email | Password |
|------|-------|----------|
| Admin | admin@insurance.com | Admin@123 |
| Agent | agent1@insurance.com | Agent@123 |
| Agent | agent2@insurance.com | Agent@123 |
| Customer | customer1@example.com | Cust@123 |
| Customer | customer2@example.com | Cust@123 |

Demo products: Health, Motor, Life, Travel insurance (with multiple plans each).

Sign in with either the email address or the registered mobile number. Demo accounts are pre-verified. New registrations and any existing unverified account must complete the 6-digit OTP — emailed by default, or also sent by SMS when enabled — before a session is issued; there is no skip option. By default the code is written to the backend log; set the AWS SES SMTP variables below to have it emailed, or the SNS variables to also send it by SMS.

## Running the Application

### Backend
```bash
cd "insurance-claim-management software/backend"
# Edit application.properties or set env vars per loadtest/              # k6 partner-integration load profile + README (M12)
# Edit application.properties or set env vars per .github/workflows/
# Edit application.properties or set env vars per ci.yml              # backend/Lambda/contract/frontend CI (M12)
# Edit application.properties or set env vars per .env.example
mvn spring-boot:run
```
Backend runs on **http://localhost:8080**.

For a packaged build:
```bash
mvn clean package
java -jar target/insurance-management-system-1.0.0.jar
```

#### OTP email delivery (AWS SES)

By default `app.otp.email.enabled=false`, so the 6-digit code is printed to the backend log:

```
=== OTP (REGISTRATION) === email=... mobile=... code=123456 ...
```

To email it instead:

1. In **AWS SES**, verify the sender address (or the whole domain) you will send from. In the SES **sandbox**, the *recipient* must also be a verified identity until you request production access.
2. In **AWS SES → SMTP settings → Create SMTP credentials**, create the SMTP username/password. These are **not** your IAM access keys.
3. Set:

```bash
OTP_EMAIL_ENABLED=true
OTP_EMAIL_FROM=no-reply@your-verified-domain.com
AWS_SES_REGION=us-east-1
MAIL_USERNAME=your-ses-smtp-username
MAIL_PASSWORD=your-ses-smtp-password
```

`MAIL_HOST` defaults to `email-smtp.${AWS_SES_REGION}.amazonaws.com` and `MAIL_PORT` to `587` (STARTTLS). Override `MAIL_HOST` directly to use a different region or any other SMTP provider. If delivery fails, the API returns `503 OTP_DELIVERY_FAILED` instead of silently claiming the code was sent.

#### OTP SMS delivery (AWS SNS, optional)

SMS is an additional delivery channel, not a replacement for email and not an independent phone-verification flow: the same 6-digit code is sent, and verifying it still marks both the email and mobile number as verified. It is disabled by default (`app.otp.sms.enabled=false`), so no SDK client is created and no SMS is sent until it is enabled.

SMS uses AWS SDK v2 (`software.amazon.awssdk:sns`). To enable it:

1. Create an IAM user or role with `sns:Publish` permission and export its credentials as `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` (or use an instance role/profile). The SDK reads these directly.
2. Set:

```bash
OTP_SMS_ENABLED=true
AWS_SNS_REGION=us-east-1
OTP_SMS_TYPE=Transactional
# Optional: alphanumeric sender ID, where the destination country supports it
OTP_SMS_SENDER_ID=
# Optional: country code used for stored numbers that have none, e.g. 91 for India
OTP_SMS_DEFAULT_COUNTRY_CODE=
```

The mobile number must be E.164 (`+919876543210`). With `OTP_SMS_DEFAULT_COUNTRY_CODE=91`, a stored local number such as `9876543210` is converted automatically. A number that cannot be converted fails with `503 OTP_DELIVERY_FAILED` instead of being silently dropped.

**Caveats:** SNS charges per SMS and has no SES-style sandbox simulator; sender-ID support and registration rules vary by country (India requires DLT registration). When both email and SMS are enabled, the code is sent on both channels and the request succeeds if at least one delivers; it fails with `503 OTP_DELIVERY_FAILED` only when both fail. Demo numbers such as `+1-555-0001` are format-valid but are not real recipients, so a real AWS account is required to confirm delivery.

#### Partner integration (M0-M12, disabled by default)

The X Bank / motor survey integration lives in `integration/` and `frontend/src`, with queue/Lambda/IaC under `infra/`. It is off by default (`app.integration.enabled=false`): integration configuration, security and persistence beans, controllers, the partner security chain, correlation filter, metrics, timeout sweeper and seeding are absent/disabled; JPA entities and repositories remain mapped/registered but no partner or integration row is read or written, no partner row is seeded and no partner is called.

With `INTEGRATION_ENABLED=true` the app:

- validates the contract envelope/payload (`EnvelopeValidator`, stable error codes), upserts configured partners (`PartnerSeeder`, `XBANK` defaulting to WireMock at `http://localhost:8090`), and validates config at startup (`IntegrationConfigurationValidator`: enabled-partner signing secret, valid http(s) base URL, paired key rotation, unique partner codes, Lambda credential);
- secures `/api/partner/**` with the HMAC-SHA256/timestamp/replay/identity filter chain and `/internal/integration/**` with a Lambda service credential, with bounded request bodies (`INTEGRATION_MAX_REQUEST_BYTES`, default 65536);
- exposes `POST /api/integration/claim-surveys` (JWT), `GET /api/integration/requests/{correlationId}` (owner/agent/admin), `POST /internal/integration/callbacks`, and ADMIN recovery (`GET /api/admin/integration/dlq`, `POST /api/admin/integration/retry/{id}`, `POST /api/admin/integration/dlq/replay/{id}`);
- calls the partner with retry/circuit breaker/bulkhead/timeouts, handles callbacks via SQS -> Lambda -> internal endpoint with dedupe/idempotency, and times out stale requests;
- emits Micrometer metrics (`integration.submit.*`, `integration.callback.*`, `integration.timeouts`, `integration.recovery.requests`, `integration.errors`) and structured logs with correlation ids; `/actuator/health` is public and other actuator endpoints are ADMIN-only;
- renders the claim survey panel with pending state, exponential-backoff polling, status badge/timeline, and the admin DLQ page in the React UI.

Signing secrets and the Lambda service credential are supplied only through environment variables (never stored in the database; masked in `toString()`). Minimal local example (see `.env.example` for the full list):

```bash
INTEGRATION_ENABLED=true
INTEGRATION_MAX_REQUEST_BYTES=65536
XBANK_ENABLED=true
XBANK_BASE_URL=http://localhost:8090
XBANK_CONNECT_TIMEOUT_MS=2000
XBANK_READ_TIMEOUT_MS=5000
XBANK_CALLBACK_TIMEOUT_SECONDS=1800
XBANK_SCHEMA_VERSION=1.0
XBANK_ACTIVE_KEY_ID=xbank-2026-01
XBANK_NEXT_KEY_ID=
XBANK_ACTIVE_KEY_SECRET=
XBANK_NEXT_KEY_SECRET=
LAMBDA_SERVICE_KEY_ID=
LAMBDA_SERVICE_SECRET=
```

Keep the partner list in one property source (the shipped `application.properties` does) and override values through these env placeholders - Spring Boot replaces, rather than merges, an indexed list from a higher-precedence property source. See `docs/architecture/PARTNER_INTEGRATION.md` for the contract and M0-M12 notes, `docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md` for operations, and `docs/security/PARTNER_INTEGRATION_SECURITY_REVIEW.md` for the threat model and residual risks.
### Frontend
```bash
cd "insurance-claim-management software/frontend"
npm install
npm run dev
```
Frontend runs on **http://localhost:5173** and proxies `/api` to `http://localhost:8080`.
Open **http://localhost:5173/** for the public landing page, then sign in with a demo account.

Production build check: `npm run build` (also run `npx tsc --noEmit` for a strict type check).

## Swagger / API Documentation

Once the backend is running, Swagger UI is available at:
```
http://localhost:8080/swagger-ui/index.html
```
OpenAPI docs: `http://localhost:8080/v3/api-docs`

## Key Business Rules (per SRS)

- Public registration creates **CUSTOMER** accounts only (no public Admin/Agent registration).
- Admin creates Agent accounts internally.
- New policies start as **PENDING_PAYMENT**.
- A policy becomes **ACTIVE** only after the first successful payment >= required premium.
- Failed/Pending payments do NOT activate policies.
- Claims can only be raised against **ACTIVE** policies; claim amount must not exceed coverage.
- Claim lifecycle: SUBMITTED → UNDER_REVIEW (agent) → RECOMMENDED_FOR_APPROVAL/REJECTION (agent) → APPROVED/REJECTED (admin only).
- Approved/Rejected claims cannot be modified.
- Products/Plans are deactivated (not hard-deleted). Policies/payments/claims/history are never hard-deleted.
- Payments are **simulated** (no real gateway).
- Passwords are hashed with BCrypt and never logged/returned.
- Customers access only their own data; ownership enforced on the backend.

## Out of Scope (per SRS)

Real payment gateways, real KYC, general notification emails/SMS beyond the verification OTP, cloud document storage, AI fraud detection, microservices, Docker/Kubernetes, real underwriting, policy renewal automation, refund processing, claim settlement bank transfers.

## Future Scope (Documented, Not Implemented)

External partner integration (Axis Bank, YBL Bank) via a future integration layer and microservices. See:
- `docs/future-scope/FUTURE_MICROSERVICES_INTEGRATION.md`
- `docs/architecture/SYSTEM_ARCHITECTURE.md`

Partner integration (X Bank / motor survey flow) is complete through **M0-M12** and covered by tests; the feature stays off by default (`INTEGRATION_ENABLED=false`). See:
- `docs/architecture/PARTNER_INTEGRATION.md` - envelope, flows, error taxonomy, state machine, roadmap, M0-M12 implementation notes
- `docs/architecture/adr/` - ADR-0001 ... ADR-0007
- `docs/contracts/partner-integration/` - JSON Schemas, fixtures, `validate_fixtures.py`
- `docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md` - alarms, DLQ replay, retry, key rotation, rollback
- `docs/security/PARTNER_INTEGRATION_SECURITY_REVIEW.md` - threat model, controls, residual risks
- `loadtest/partner-integration.k6.js` + `loadtest/README.md` - k6 submit/poll load profile
## Testing

The project is verified end to end against the SRS:

- **API, RBAC and Swagger:** all three demo logins, structured 401/403 responses, all list endpoints, pagination/sorting/filter validation, OpenAPI groups.
- **Business flows:** registration → profile completion → purchase → premium payment (`ACTIVE`) → claim → agent review/recommendation → admin decision, with claim history actor tracking.
- **Edge cases:** failed/partial payments, cancelled/expired policies, duplicate references, coverage limits, customer data isolation, inactive plan/product guards, soft-deleted users.
- **Frontend:** every admin/agent/customer page renders without console errors, and the main UI flows (admin decision, policy cancellation, agent payment recording, customer registration/purchase/payment/claim, product/plan CRUD, landing-page CTAs) are exercised in a headless browser.

Automated coverage lives in `backend/src/test` (**323 tests in 48 suites**), `infra/lambda` (**8 tests in 1 suite**), contract fixtures (**17/17**, validated by `docs/contracts/partner-integration/validate_fixtures.py`) and `frontend/src` (**112 Vitest tests in 13 files**); see `docs/TESTING.md`. CI (`.github/workflows/ci.yml`) runs backend, Lambda, contract-fixture and frontend checks on push/PR. The manual end-to-end checks above are run against a live backend and PostgreSQL instance.

See `docs/SRS_COMPLIANCE.md` for the acceptance-criteria and exception mapping.

## Limitations

- PostgreSQL must be installed and running separately.
- Document upload is simulated (document references only, no actual file storage).
- Forgot-password is omitted (not in the SRS; the verification OTP is used only for account verification).
