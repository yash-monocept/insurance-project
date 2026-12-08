# Insurance Policy and Claim Management System

A full-stack, modular monolithic Insurance Policy and Claim Management System with a Spring Boot backend and React frontend, built per the Software Requirements Specification (SRS).

## Overview

This system manages the complete lifecycle of insurance products, plans, customers, policies, premium payments, and claims. It supports three user roles (Admin, Agent, Customer) with JWT-based role-based access control.

The frontend includes a public marketing landing page at `/` (separate from the authenticated apps), and role-specific dashboards at `/admin`, `/agent`, and `/customer`.

**Architecture:** Modular monolith (backend) + React SPA (frontend). External partner integration (Axis Bank, YBL Bank, etc.) and microservices are documented as future scope only — NOT implemented.

## Technology Stack

### Backend
- Java 21, Spring Boot 3.3.5, Maven
- Spring Web, Spring Data JPA, Hibernate
- MySQL 8.x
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
│   ├── architecture/
│   ├── api/
│   └── future-scope/
├── .env.example
├── PROJECT_PLAN.md
└── README.md
```

## Prerequisites

- **Java 21** (JDK 21)
- **Maven 3.x**
- **Node.js 18+** and **npm**
- **MySQL 8.x** running locally (default `root` / `root` in `application.properties`; override with environment variables)

> **Note:** MySQL must be running before the backend starts. The app creates the `insurance_db` database if it does not exist and applies the schema automatically (`ddl-auto=update`).

## Database Setup

1. Install MySQL 8.x locally.
2. Create a database (e.g., `insurance_db`).
3. Copy `.env.example` to `backend/.env` (or edit `backend/src/main/resources/application.properties`) and set:
   - `SPRING_DATASOURCE_URL=jdbc:mysql://localhost:3306/insurance_db?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC`
   - `SPRING_DATASOURCE_USERNAME=your_mysql_user`
   - `SPRING_DATASOURCE_PASSWORD=your_mysql_password`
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

Sign in with either the email address or the registered mobile number. Demo accounts are pre-verified. New registrations and any existing unverified account must complete the 6-digit OTP sent to the account's email address before a session is issued; there is no skip option. By default the code is written to the backend log; set the AWS SES SMTP variables below to have it emailed.

## Running the Application

### Backend
```bash
cd "insurance-claim-management software/backend"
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

Real payment gateways, real KYC, email/SMS notifications, cloud document storage, AI fraud detection, microservices, Docker/Kubernetes, real underwriting, policy renewal automation, refund processing, claim settlement bank transfers.

## Future Scope (Documented, Not Implemented)

External partner integration (Axis Bank, YBL Bank) via a future integration layer and microservices. See:
- `docs/future-scope/FUTURE_MICROSERVICES_INTEGRATION.md`
- `docs/architecture/SYSTEM_ARCHITECTURE.md`

## Testing

The project is verified end to end against the SRS:

- **API, RBAC and Swagger:** all three demo logins, structured 401/403 responses, all list endpoints, pagination/sorting/filter validation, OpenAPI groups.
- **Business flows:** registration → profile completion → purchase → premium payment (`ACTIVE`) → claim → agent review/recommendation → admin decision, with claim history actor tracking.
- **Edge cases:** failed/partial payments, cancelled/expired policies, duplicate references, coverage limits, customer data isolation, inactive plan/product guards, soft-deleted users.
- **Frontend:** every admin/agent/customer page renders without console errors, and the main UI flows (admin decision, policy cancellation, agent payment recording, customer registration/purchase/payment/claim, product/plan CRUD, landing-page CTAs) are exercised in a headless browser.

`backend/src/test` is reserved for additional automated tests; the suite above is run against a live backend and MySQL instance.

See `docs/SRS_COMPLIANCE.md` for the acceptance-criteria and exception mapping.

## Limitations

- MySQL must be installed and running separately.
- Document upload is simulated (document references only, no actual file storage).
- Forgot-password is omitted (no email system per SRS).
