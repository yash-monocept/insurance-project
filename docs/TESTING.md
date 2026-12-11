# Testing

| Layer | Command | Suites | Tests |
|---|---|---|---|
| Backend (Spring Boot) | `cd backend && mvn test` | 14 | 133 |
| Frontend (React) | `cd frontend && npm test` | 9 | 78 |
| Frontend lint | `cd frontend && npm run lint` | – | 0 problems |

Backend tests run against an in-memory H2 database (`src/test/resources/application.properties`), so no PostgreSQL or Docker is needed. The `DatabaseSeeder` still runs, so the demo admin and agent accounts exist during tests.

## Backend

**Unit and configuration tests** (Mockito; configuration tests use a minimal Spring context, no database):

| Suite | Proves |
|---|---|
| `QueryValidatorTest` | Page/size limits, default sort, allow-listed sort fields (SRS 26) |
| `JwtUtilTest` | Token carries identity + role only, never the password; expired, tampered and foreign-key tokens are rejected (SRS 23.3) |
| `ClaimServiceTest` | Every claim status transition, coverage limit, future incident date, ownership (SRS 15, 17.7) |
| `PolicyServiceTest` | Purchase rules, incomplete profile, activation only on full premium, cancel, expiry (SRS 14) |
| `OtpServiceImplTest` | OTP generation, cooldown, expiry, attempt limits, and send-before-store (FR-AUTH) |
| `SmtpOtpSenderTest` | SES SMTP delivery and the `OTP_DELIVERY_FAILED` (503) mapping |
| `SnsOtpSenderTest` | E.164 normalization, the SNS publish payload, and the `OTP_DELIVERY_FAILED` (503) mapping (mocked client, no AWS call) |
| `CompositeOtpSenderTest` | Multi-channel delivery succeeds when at least one channel works and fails only when all do |
| `OtpDeliveryConfigTest` | Channel selection: log only, email only, SMS only, or both |

**Integration tests** (full app + MockMvc over HTTP, exercising security filters, validation and the database together):

| Suite | Proves |
|---|---|
| `AuthAndSecurityIntegrationTest` | Registration always creates a CUSTOMER, 401 vs 403 behaviour, inactive users locked out, passwords never returned (AC-001..006) |
| `PolicyClaimLifecycleIntegrationTest` | Purchase → pay → claim → review → recommend → approve end to end, with history; customers cannot touch each other's data (AC-009..021) |
| `ProductPlanIntegrationTest` | Duplicate names, plan validation, deactivation (AC-007, AC-008) |
| `PaginationIntegrationTest` | Defaults, limits, invalid sort/page on all 7 list APIs; server-side keyword and status filters (AC-025..029) |
| `SrsDefectRegressionIntegrationTest` | One test per defect found in the SRS audit (claim-document data leak, profile creation, filters, 500 on missing start date, inactive products, role-before-validation). Keeps them fixed. |

## Frontend

Vitest + React Testing Library in jsdom. API calls are mocked at the `services/api` boundary, so the tests run without a backend.

| Suite | Proves |
|---|---|
| `lib/pagination.test.ts` | Empty filters are not sent; "Showing x–y of n" maths |
| `components/Pagination.test.tsx` | Previous/Next enable/disable correctly and request the right page |
| `hooks/usePagedList.test.tsx` | Page + filters go to the server; changing a filter returns to page 1 without requesting a stale page |
| `services/api.test.ts` | Bearer token on every request; a 401 ends the session and redirects to `/login` |
| `context/AuthContext.test.tsx` | Login/logout persistence; corrupt or unknown-role sessions are discarded |
| `App.test.tsx` | Route guards follow the SRS 13 access matrix for anonymous, customer, agent and admin users |
| `pages/shared/ClaimDetail.test.tsx` | Each role sees exactly the claim actions the lifecycle allows; remarks are required and sent |
| `pages/admin/Policies.test.tsx` | A real list page: server pagination, server search finds records beyond page 1, cancel refreshes the list |
| `pages/auth/Login.test.tsx` | Login form validation, unverified-account OTP flow and error rendering |

## Pagination design

Lists are paginated on the server: the browser only ever holds one page.

- **Backend:** every list endpoint accepts `page`, `size` (max 100), `sortField`, `sortDir` plus filters, validated by `QueryValidator`. Policies, claims and payments also accept `keyword`.
- **Frontend:** `usePagedList` (`src/hooks`) wraps React Query, keeps the previous page on screen while the next loads, and resets to page 1 when a filter changes. `Pagination` (`src/components`) renders the footer. Search boxes are debounced (`useDebouncedValue`) so typing sends one request.
- **Pickers** (choose a customer/policy in a form) search the server and show the top 20 matches instead of loading every record.
