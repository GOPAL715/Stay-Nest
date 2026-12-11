# StayNest

An Airbnb-style property rental platform built as a full-stack monorepo. StayNest ships two React 19 frontends — a customer-facing web app and an admin/host portal — powered by a single Spring Boot 4.2 REST API backed by PostgreSQL.

---

## Tech Stack

| Layer | Technology |
|---|---|
| **Backend Language** | Java 25 |
| **Backend Framework** | Spring Boot 4.2 (Spring Framework 7, Jackson 3) |
| **ORM** | Spring Data JPA / Hibernate |
| **Database** | PostgreSQL 18 (Docker) |
| **Cache & Rate Limiting** | Redis 8 (search/detail/amenities cache + auth/AI rate limits); in-memory fallback in `dev`, no-op in `test` |
| **Schema Migrations** | Liquibase (`.sql` changelogs) |
| **Object Mapping** | MapStruct 1.6+ |
| **Security** | Spring Security 7 + JJWT (JWT + Refresh Tokens) |
| **API Documentation** | SpringDoc OpenAPI 3.2 (Swagger UI) |
| **Testing** | JUnit 5 + Mockito (backend), Vitest (frontends) |
| **Build Tool** | Maven |
| **Containerisation** | Docker + Docker Compose |
| **Frontend Framework** | React 19.3 |
| **Routing** | TanStack Router |
| **Server State** | TanStack Query |
| **Forms** | React Hook Form + Zod 4 |
| **Styling** | Tailwind CSS 4 (CSS-first `@theme` config) |
| **HTTP Client** | Native Fetch API with JWT interceptor |
| **Map** | Leaflet + React-Leaflet (customer app) |
| **Payments (bonus)** | Razorpay (test mode) |

---

## Monorepo Structure

```
staynest/
├── apps/
│   ├── customer/          # React 19 customer web app (search, book, trips)
│   │   ├── src/
│   │   ├── package.json
│   │   └── vite.config.ts
│   └── admin/             # React 19 admin / host portal
│       ├── src/
│       ├── package.json
│       └── vite.config.ts
├── services/
│   └── api/               # Spring Boot 4.2 REST API
│       ├── src/
│       ├── pom.xml
│       └── Dockerfile
├── docker-compose.yml
├── .env.example
├── .gitignore
└── README.md
```

---

## Prerequisites

| Tool | Version |
|---|---|
| Java | 25 |
| Maven | 3.9+ |
| Node.js | 24 LTS (22.12+ also satisfies Vite 8 / Vitest 5 engines) |
| Docker | latest |
| Docker Compose | v2+ |

---

## Quick Start (Full Stack)

The fastest way to get everything running is with Docker Compose. This starts PostgreSQL and the Spring Boot API together, applies all Liquibase migrations, and exposes the API on port 8080.

1. Copy the environment file and fill in your values:

```bash
cp .env.example .env
```

2. Start the full stack:

```bash
docker-compose up --build
```

The API will be available at `http://localhost:8080`. Swagger UI is at `http://localhost:8080/api/v1/docs`.

> The frontends can also run containerised (nginx serving the production build) under the `web` profile:
>
> ```bash
> docker-compose --profile web up -d --build
> ```
>
> Customer at `http://localhost:5173`, admin at `http://localhost:5174`. The `VITE_*` build args are browser-side URLs — override `VITE_API_BASE_URL` if the API is not published on the host's port 8080. Or run the frontends with `npm run dev` as below.

---

## Manual Dev Setup

### Backend

```bash
cd services/api
mvn spring-boot:run
```

The API starts on port `8080`. Make sure PostgreSQL is running and your `.env` variables are set (or exported in your shell).

### Customer Frontend

```bash
cd apps/customer
npm install
npm run dev
```

Runs at `http://localhost:5173`.

### Admin Frontend

```bash
cd apps/admin
npm install
npm run dev
```

Runs at `http://localhost:5174`.

---

## Frontend Quality Commands

Both frontends are standalone npm apps — run these from the app directory.

| Command | Purpose |
|---|---|
| `npm run lint` | ESLint (flat config) over all TS/TSX sources |
| `npm test` | Vitest in **watch** mode for local development |
| `npm run test:run` | Vitest single run — use in CI |
| `npm run test:coverage` | Single run with a V8 coverage report (`coverage/`) |
| `npm run build` | `tsc -b` type-check, then production bundle |

```bash
# Customer — apps/customer
cd apps/customer
npm run lint
npm run test:run
npm run build

# Admin — apps/admin
cd apps/admin
npm run lint
npm run test:run
npm run build
```

### Tests

- Test files are **co-located with the source** they cover, named `*.test.ts` / `*.test.tsx`
  (e.g. `src/utils/format.ts` → `src/utils/format.test.ts`).
- Because they live under `src`, `npm run build` type-checks them via `tsc -b`. A test with a
  type error therefore fails the build. They are not bundled — nothing imports them.
- Shared setup lives in `src/test/setup.ts` (jest-dom matchers + `cleanup` after each test).
- **No backend is required.** API calls are stubbed at the module boundary with `vi.mock`, and
  `fetch` is stubbed per-test with `vi.stubGlobal`. There is no global app-level mocking.
- Leaflet is never loaded in tests: components that use it are stubbed at the component boundary.
- Coverage is a **baseline report, not a gate** — no thresholds are enforced, so the build
  cannot fail because of a percentage.

### Lint

- Configured via `eslint.config.js` (flat config) in each app.
- `typescript-eslint` **recommended** preset, deliberately *not* type-aware — type checking is
  already done by `tsc -b` during the build.
- React Hooks rules are enabled in classic mode; the React-Compiler preset is intentionally off
  (the project does not use React Compiler).
- `react-refresh/only-export-components` applies to `src/components/**` only.
- `reportUnusedDisableDirectives` is `error`, so a stale `eslint-disable` comment fails the lint.
- Underscore-prefixed unused bindings are allowed (`^_`), matching the rest-destructuring style
  already used in the source.

---

## Session Security

Access and refresh tokens are handled differently on purpose:

| Credential | Storage | Lifetime |
|---|---|---|
| Access token (JWT) | JavaScript **memory only** — never `localStorage` | 15 min |
| Refresh token | **HttpOnly cookie** — never readable by JavaScript | 7 days |

```
login
  └─ POST /api/v1/auth/login
       └─ Set-Cookie: staynest_refresh=…; HttpOnly; Secure; SameSite=None; Path=/api/v1/auth
       └─ body: { accessToken, user }        ← NO refreshToken field exists

page load / 401
  └─ GET  /api/v1/auth/csrf                 (issues the XSRF-TOKEN cookie)
  └─ POST /api/v1/auth/refresh  (cookies attached automatically)
       └─ rotates: old token revoked, new token issued, cookie replaced
       └─ if an already-rotated token is replayed → REUSE DETECTED
            → the whole rotation family is revoked, user must sign in again

logout
  └─ POST /api/v1/auth/logout  → session revoked + cookie expired
```

The refresh token appears in **no** JSON body — login, refresh, register, logout
or error responses. `AuthResponse` has no refresh-token field at all; the raw
value is carried in a separate `AuthSession` holder that is never serialized, so
the leak is structurally impossible rather than merely absent today.

Refresh tokens are stored server-side as a **keyed HMAC-SHA-256 hash** only
(`refresh_tokens.token_hash`); the raw value is never written to the database
or logged. A stolen database cannot be used to recover a usable token.

`SameSite=None` is required because the frontends are served from a different
origin to the API. Browsers only accept `SameSite=None` together with
`Secure`, so `Secure` is forced on whenever `None` is used. For a single-host
deployment set `REFRESH_COOKIE_SAME_SITE=Lax` for a tighter posture.

### CSRF

`HttpOnly` does **not** prevent CSRF — the browser still attaches the refresh
cookie to a cross-site request — so `/auth/refresh` and `/auth/logout` use the
**double-submit** pattern:

| Piece | Value |
|---|---|
| Cookie | `XSRF-TOKEN` (deliberately **not** HttpOnly) |
| Header | `X-XSRF-TOKEN` |
| Protected | `POST /api/v1/auth/refresh`, `POST /api/v1/auth/logout` |

A cross-site attacker can make the browser **send** cookies, but the
same-origin policy stops it **reading** them, so it cannot set a matching
header. That asymmetry is the entire protection, and it is why the CSRF cookie
is readable by JavaScript while the refresh cookie is not. The CSRF token
authorises nothing on its own.

The two cookies are unrelated values. Conflating them would either expose the
refresh token to JavaScript or break the comparison.

`GET /api/v1/auth/csrf` exists because Spring Security 6 materialises the CSRF
cookie lazily, and with protection scoped to refresh/logout no other request
resolves it — a cold page load would otherwise reach `/auth/refresh` with no
token. The SPA calls it once at startup. It also returns the token in its JSON
body (`CsrfResponse`): the cookie belongs to the API origin, so on cross-site
deployments (Vercel → Render) the frontend origin cannot read it via
`document.cookie` — the SPA therefore keeps the body token in memory and
echoes that. The token is not a secret; CORS (configured origins only) is what
stops an arbitrary origin reading the credentialed bootstrap response.

All other endpoints are authenticated with a bearer JWT, which a browser cannot
attach automatically, so CSRF protection there would add a header requirement
across the whole API for no benefit. `X-XSRF-TOKEN` is allow-listed in CORS so
the preflight succeeds cross-origin.

> **Known limitation (double-submit):** this pattern defends against a
> cross-site page, not against an attacker who can plant a cookie on the API
> origin (cookie-tossing from a sibling subdomain). For single-site
> deployments this is now closable: set `CSRF_COOKIE_HOST_PREFIX=true` (API)
> and build the SPAs with `VITE_CSRF_COOKIE_NAME=__Host-XSRF-TOKEN`, which
> renames the cookie to `__Host-XSRF-TOKEN` with `Path=/` + `Secure` — browsers
> then refuse values planted by any subdomain. It requires one registrable
> domain over HTTPS (localhost excepted) and must stay **off** on the
> cross-site Vercel → Render topology. See DEPLOY.md.

**Rate limiting** covers login, register, forgot/reset password, verify-OTP,
resend-OTP and refresh. Counters are Redis-backed so limits hold across every
instance; the `dev` profile falls back to an in-memory counter. Limits are
bounded windows, so a user is never permanently locked out. Exceeding one
returns `429`.

---

## AI Concierge

The customer app ships a floating **AI Assistant** chat widget (every authenticated page). It posts the conversation to `POST /api/v1/ai/chat`, which:

- extracts city / guests / budget / property type from the latest message and runs the **same property search** as the search page — suggestions are always real, bookable listings, rendered by the widget as cards;
- answers common questions (payments, refunds, cancellation, hosting) from built-in templates;
- is authenticated and rate-limited per user (20/min by default, Redis-backed like the auth limits).

Two providers, selected by `AI_PROVIDER` (mirroring the payments demo/live split):

| Provider | Behaviour |
|---|---|
| `demo` (default) | Deterministic template answers. **No API key, no cost, works offline** — including the free-tier deployment. |
| `ollama` | A **local Ollama** model — free and private, no key. Easiest path needs **no host install**: `docker compose --profile ai up -d` starts the bundled `ollama/ollama` container (models persist in the `ollama_data` volume), then pull a model once with `docker compose exec ollama ollama pull llama3.2:3b`. The compose defaults already point the API at `http://ollama:11434/v1`. Or install Ollama on the host (`ollama pull llama3.2:3b`, `AI_BASE_URL=http://localhost:11434/v1`). |
| `openai-compatible` | A hosted LLM (OpenAI, Groq, OpenRouter, …) via `AI_BASE_URL` + `AI_API_KEY` + `AI_MODEL`. |

For the two LLM providers the model writes the prose; the structured suggestions still come from search, and any remote failure falls back to demo answers instead of erroring.

---

## Environment Variables

Copy `.env.example` to `.env` in the project root and fill in every value. The `.env` file is gitignored — never commit it.

| Variable | Description |
|---|---|
| `POSTGRES_DB` | PostgreSQL database name |
| `POSTGRES_USER` | PostgreSQL username |
| `POSTGRES_PASSWORD` | PostgreSQL password |
| `JWT_SECRET` | 256-bit hex secret for signing JWTs (generate with `openssl rand -hex 32`) |
| `JWT_ACCESS_EXPIRY_MS` | Access token TTL in ms (default: `900000` = 15 min) |
| `JWT_REFRESH_EXPIRY_MS` | Refresh token TTL in ms (default: `604800000` = 7 days) |
| `MAIL_HOST` | SMTP host (use `localhost` with MailHog for local dev) |
| `MAIL_PORT` | SMTP port (use `1025` for MailHog, `587` for SendGrid) |
| `MAIL_USERNAME` | SMTP username / API key |
| `MAIL_PASSWORD` | SMTP password / API key secret |
| `EMAIL_FROM` | Sender address for outbound emails |
| `APP_BASE_URL` | Backend base URL (used in email links) |
| `FRONTEND_CUSTOMER_URL` | Customer app origin (used for CORS) |
| `FRONTEND_ADMIN_URL` | Admin app origin (used for CORS) |
| `RAZORPAY_KEY_ID` | Razorpay test key ID (bonus feature) |
| `RAZORPAY_KEY_SECRET` | Razorpay test key secret (bonus feature) |
| `RAZORPAY_WEBHOOK_SECRET` | Razorpay webhook signing secret — **separate from the key secret**. Razorpay signs server-to-server webhook deliveries with this value, so verifying a webhook with `RAZORPAY_KEY_SECRET` never matches. Webhooks are rejected when this is unset. |
| `AI_PROVIDER` | Concierge provider: `demo` (default, no key) or `openai-compatible` |
| `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL` | LLM endpoint, key and model — only used when `AI_PROVIDER=openai-compatible` |

### Payment lifecycle

A booking reaches `CONFIRMED` when the host approves it (or immediately for
`INSTANT_BOOK`). Payment follows confirmation — it does not confirm a booking.
Payment state is:

```
CREATED ──► PAID ──► REFUNDED
   │
   └──► FAILED ──► (retry reuses the same row, back to CREATED)
```

Rules the code enforces, each with a test:

- **The amount is server-side.** `POST /payments/orders` accepts only a
  `bookingId`; the total comes from the booking. A tampered `amount` in the
  body is ignored.
- **One booking, one payment row.** Enforced by a unique index, not just an
  application check. A retry after failure reuses the row — the previous
  implementation inserted a second one and the constraint turned it into an
  opaque 500, so a failed payment could never be retried.
- **Success requires a signature.** The browser callback supplies only the
  order id, payment id and signature; all three are verified server-side. A
  rejected signature leaves the payment retryable instead of poisoning it.
- **No transaction spans a provider call.** Order creation and refunds run
  validate → *provider call with no transaction open* → persist.
- **Webhooks are authoritative and idempotent.** Verified against the raw body
  with `RAZORPAY_WEBHOOK_SECRET`, de-duplicated in `payment_provider_events`
  (unique on provider + event id), and applied through explicit transitions —
  a late `payment.failed` cannot downgrade a capture, and a replayed capture
  cannot un-refund a payment.
- **Refunds are bounded.** The requested amount is checked against what was
  actually paid minus what was already returned; over-refunding is refused.
- **`Idempotency-Key` on `POST /orders`, `/verify` and `/refund`.** Backed by
  the `payment_idempotency_keys` table, scoped to user + operation. Records
  survive a restart and work across instances. Reusing a key for a different
  request is rejected.

See `.env.example` for the full list with comments.

---

## API Documentation

Swagger UI is served at:

```
http://localhost:8080/api/v1/docs
```

All endpoints are documented with request/response schemas. No authentication is required to access the docs UI.

---

## Running Tests

```bash
cd services/api
mvn verify   # runs the full suite, then the JaCoCo coverage gate
```

Tests are JUnit 5 + Mockito service-layer tests plus embedded-PostgreSQL integration tests (auth cookies, payments lifecycle/concurrency, booking overlap, AI chat security). JaCoCo reports land in `target/site/jacoco`, and `mvn verify` enforces a bundle line-coverage gate of 99% (measured 99.8% line / 92.5% branch / 613 tests, 2026-12-10/11: service tests for reviews/host-applications/messages/geocoding/email/rate-limiting/factory/mappers, standalone MockMvc tests for every controller, PaymentService/AuthService/BookingService branch tests, a JPA specification integration test, security-primitive tests, and Razorpay signature + order/refund seam tests that caught boolean-handling and secret-decoding bugs in the live paths). Test classes cover: `AuthServiceImpl`, `PropertyServiceImpl`, `BookingServiceImpl`, `AdminListingServiceImpl`, `AdminUserServiceImpl`, and `NotificationServiceImpl`.

The same checks run in GitHub Actions (`.github/workflows/ci.yml`) on every push to `main` and every pull request: backend `mvn verify`, plus lint/test/build for both frontend apps.

---

## User Roles

| Role | Description |
|---|---|
| **Super Admin** | Full platform access including configuration (fees, policies, feature flags) |
| **Property Manager** | Reviews and moderates property listings; manages the approval queue |
| **Host** | Creates and manages property listings; reviews booking requests; sees earnings |
| **Guest** | Searches and books properties; manages trips; writes reviews |
| **Support Agent** | Views user history; manages bookings on behalf of users; handles escalations |

> The `SUPER_ADMIN` account is seeded via Liquibase on first startup — there is no self-registration for admins.

---

## Key Endpoints

All responses follow the standard `ApiResponse<T>` envelope:

```json
{
  "success": true,
  "message": "Operation successful",
  "data": {},
  "timestamp": "2026-06-12T10:00:00Z",
  "path": "/api/v1/properties"
}
```

### Auth — `/api/v1/auth`

| Method | Path | Description |
|---|---|---|
| POST | `/register` | Register a new user |
| POST | `/login` | Login → returns JWT access + refresh token |
| POST | `/refresh` | Rotate refresh token → new access token |
| POST | `/logout` | Invalidate refresh token |
| GET | `/verify-email?token=` | Verify email address |
| POST | `/forgot-password` | Send password reset link |
| POST | `/reset-password` | Reset password via token |

### Properties — `/api/v1/properties`

| Method | Path | Description |
|---|---|---|
| GET | `/` | Search properties (location, dates, guests, filters) |
| GET | `/{propertyId}` | Get property detail |
| POST | `/` | Create listing (Host) |
| PUT | `/{propertyId}` | Update listing (Host owner) |
| PATCH | `/{propertyId}/submit` | Submit listing for review |
| GET | `/my-listings` | Get own listings (Host) |
| GET | `/{propertyId}/availability` | Get availability calendar |
| POST | `/{propertyId}/availability/block` | Block date range (Host) |

### Bookings — `/api/v1/bookings`

| Method | Path | Description |
|---|---|---|
| POST | `/` | Create booking (Guest) |
| GET | `/my-trips` | Guest's own bookings |
| GET | `/host-bookings` | Bookings for host's properties |
| GET | `/{bookingId}` | Get booking detail |
| PATCH | `/{bookingId}/confirm` | Confirm request-to-book (Host) |
| PATCH | `/{bookingId}/cancel` | Cancel booking |

### Admin — `/api/v1/admin`

| Method | Path | Description |
|---|---|---|
| GET | `/listings/pending` | Moderation queue |
| PATCH | `/listings/{propertyId}/approve` | Approve listing |
| PATCH | `/listings/{propertyId}/reject` | Reject listing with reason |
| PATCH | `/listings/{propertyId}/suspend` | Suspend active listing |
| GET | `/bookings` (via `/api/v1/bookings`) | All bookings (filterable) |
| PATCH | `/bookings/{bookingId}/refund` | Issue full or partial refund |
| GET | `/config` | Platform configuration |
| PUT | `/config/{configKey}` | Update platform setting |

Full API reference with all parameters and response schemas: `http://localhost:8080/api/v1/docs`

---

## Deployment

Free-tier deployment targets:

| Component | Platform | URL |
|---|---|---|
| Customer frontend | Vercel | `https://<customer-vercel-url>` |
| Admin frontend | Vercel | `https://<admin-vercel-url>` |
| Backend API | Render (Docker, free) | `https://<render-api-url>` |
| Database | Supabase PostgreSQL (free) | configured via `SPRING_DATASOURCE_URL` |
| Swagger | served by the API | `https://<render-api-url>/api/v1/docs` |
| Redis | Render Key Value (free, internal) | provisioned by `render.yaml`; the `dev` profile falls back to in-memory |

**Backend (one-click):** `render.yaml` at the repo root is a Render Blueprint — in the Render dashboard choose *New → Blueprint*, point it at this repo, and fill in the prompted values (Supabase datasource, frontend URLs, bootstrap admin). It creates the Docker web service (`services/api`, health check `/actuator/health`) plus an internal Redis instance, with `SPRING_PROFILES_ACTIVE=prod` so caching and rate limiting use Redis.

Render environment variables: `PORT` (provided by Render), `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `JWT_SECRET`, `FRONTEND_CUSTOMER_URL`, `FRONTEND_ADMIN_URL`, `EMAIL_VERIFICATION_REQUIRED=false` (cloud demo), `PAYMENTS_DEMO_MODE=true`, `ADMIN_EMAIL`, `ADMIN_PASSWORD` (bootstrap only), `REDIS_HOST`/`REDIS_PORT` (wired from the Key Value service by the Blueprint).

Vercel customer: `VITE_API_BASE_URL`, `VITE_EMAIL_VERIFICATION_REQUIRED=false`, `VITE_ADMIN_PORTAL_URL`. Vercel admin: `VITE_API_BASE_URL`.

**Step-by-step (accounts, exact values to paste, deployment order, verification checklist, troubleshooting, and the single-server alternative): see [DEPLOY.md](DEPLOY.md).**

---

## Demo Flows

### Guest: Search and Book

1. Register on the customer app → verify your email → log in.
2. On the home page, enter a location, check-in/check-out dates, and guest count → click Search.
3. Use the filters (price range, amenities, property type) to narrow results.
4. Click a listing card to open the detail page — review photos, amenities, host info, and availability calendar.
5. Select your dates and click **Reserve** — review the itemised price breakdown (nightly rate × nights + platform fee + taxes = total).
6. Confirm the booking — if the listing is **Instant Book**, it's confirmed immediately; if **Request to Book**, it's pending until the host accepts.
7. View your booking in **My Trips**.

### Host: Create a Listing

1. Log in to the admin/host portal.
2. Navigate to **My Listings** → **Create New Listing**.
3. Complete the 6-step form: Basic Info → Location → Amenities → Photos → Pricing → Availability.
4. Save as **Draft** at any point to resume later.
5. When ready, click **Submit for Review** — the listing moves to `PENDING` and appears in the Property Manager's moderation queue.
6. You'll receive an email once the listing is approved or if changes are requested.

### Admin: Approve a Listing

1. Log in to the admin portal as a Property Manager or Super Admin.
2. Open the **Moderation Queue** (sorted oldest-first).
3. Click a pending listing to review its details, photos, and pricing.
4. Choose one of: **Approve** (moves to `ACTIVE`, host notified), **Reject** (returns to `DRAFT`, host emailed with reason), or **Request Changes** (host notified with a comment).
5. Approved listings are immediately searchable by Guests.
