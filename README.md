# StayNest

**Find a place to stay, book it, or rent out your own home — all in one website.**

StayNest works like Airbnb. Guests search homes, pick their dates, and book.
Hosts list their property and approve bookings. Admins check every new
listing before it goes live, so guests only see approved homes.

This README is written for **everyone** — you do not need to be a programmer
to run or use StayNest. The first sections are step-by-step instructions in
plain language. Technical details are collected at the end, under
[For developers](#9-for-developers-optional).

---

## Contents

1. [What you get](#1-what-you-get)
2. [What you need before you start](#2-what-you-need-before-you-start)
3. [Run StayNest on your computer (easiest way)](#3-run-staynest-on-your-computer-easiest-way)
4. [Open the websites](#4-open-the-websites)
5. [How to use StayNest](#5-how-to-use-staynest)
6. [The settings file (.env) explained](#6-the-settings-file-env-explained)
7. [If something goes wrong](#7-if-something-goes-wrong)
8. [Project map](#8-project-map)
9. [For developers (optional)](#9-for-developers-optional)

---

## 1. What you get

StayNest is three programs working together:

| Part | What it does | Address on your computer |
|---|---|---|
| **Customer website** | The website guests use to search, book, and manage trips | <http://localhost:5173> |
| **Admin / Host portal** | The website hosts and admins use to manage homes and bookings | <http://localhost:5174> |
| **Backend (API)** | The "engine" behind both websites — accounts, search, bookings, payments | <http://localhost:8080> |
| **Database** | Stores users, homes, bookings, and payments (starts automatically) | — |

**Main features**

- **Guests:** search homes by place, dates, and guests; filter by price,
  type, and facilities; see photos, a map, and an availability calendar;
  book in a few clicks (some homes are "Instant Book", others need the
  host's approval); manage trips, cancel, and leave reviews.
- **Hosts:** create a listing with a guided 6-step form (basic info,
  location, facilities, photos, price, availability), save it as a draft,
  submit it for review, block busy dates on a calendar, and approve or
  decline booking requests.
- **Admins:** approve or reject new listings, manage users and bookings,
  issue refunds, view revenue/payout reports, and adjust platform settings.
- **Everyone:** secure accounts, password reset, email verification,
  real-time notifications, and an AI assistant chat that helps guests find
  a suitable home.

---

## 2. What you need before you start

**Easiest way (recommended):** just install **Docker Desktop** and nothing
else. Docker starts the database, the backend, and both websites for you.

| You need | Why | Get it |
|---|---|---|
| Docker Desktop (latest) | Runs the whole project with one command | Docker's official website |
| A modern web browser | To open the websites and portal | Chrome / Edge / Firefox / Safari |

**Only if you want to run things by hand** (developers): Java 25,
Maven 3.9+, Node.js 24, and PostgreSQL. See
[Run it by hand](#run-it-by-hand-without-the-all-in-one-docker-setup).

---

## 3. Run StayNest on your computer (easiest way)

> **First time?** This takes about 5 minutes of setup, plus a few minutes
> the first time Docker downloads and builds everything.

### Step 1 — Open Docker

Install and open **Docker Desktop**, then wait until it says it is running.

### Step 2 — Open a terminal in this folder

Open PowerShell (Windows) or Terminal (Mac/Linux) **inside the project
folder** — the folder that contains this README and `docker-compose.yml`.

### Step 3 — Create your settings file

Copy the example settings file to a new file called `.env`:

```powershell
Copy-Item .env.example .env        # Windows PowerShell
```
```bash
cp .env.example .env               # Mac / Linux
```

Then open `.env` in any text editor and change **at least these two lines**
(for your first local try):

| Line in `.env` | Change it to |
|---|---|
| `POSTGRES_PASSWORD=your_strong_db_password_here` | Any strong password only you know |
| `JWT_SECRET=your_256_bit_hex_secret_here` | A long random secret (64 characters of random letters/numbers works locally; on Mac/Linux, `openssl rand -hex 32` generates one) |

Two more settings that make the **first local try** much easier — change
them now, and only turn them back on when you put StayNest online for real:

| Line in `.env` | Set to | Why |
|---|---|---|
| `EMAIL_VERIFICATION_REQUIRED` | `false` | Lets you register and log in instantly, without a mail server |
| `VITE_EMAIL_VERIFICATION_REQUIRED` | `false` | Same setting, for the Docker-built customer website |
| `AI_PROVIDER` | `demo` | The built-in assistant works right away — no download, no key |

Want an admin account on first start? Also uncomment these two lines in
`.env` and set your own values (keep them private):

```
ADMIN_EMAIL=admin@example.com
ADMIN_PASSWORD=your_own_password_here
```

> **Important:** `.env` holds your private passwords and secrets. Never
> share it or upload it anywhere. It is already set to stay off GitHub.

`PAYMENTS_DEMO_MODE=true` is already the default, so checkout works in
demo mode — you do **not** need real payment keys to try bookings.

### Step 4 — Start everything

```bash
docker compose --profile web up --build
```

This builds and starts the database, the backend, the customer website,
and the admin portal. The first run can take a few minutes.

### Step 5 — Optional extras

- **Test emails on your computer:** `docker compose --profile mail up -d`
  opens a fake inbox at <http://localhost:8025>
- **Local AI assistant model:** `docker compose --profile ai up -d`, then
  once: `docker compose exec ollama ollama pull llama3.2:3b`
  (or simply leave `AI_PROVIDER=demo` — see Step 3)

### To stop StayNest

Press `Ctrl+C` in the terminal, then run:

```bash
docker compose --profile web down
```

Your data is kept for next time. (Avoid `docker compose down -v` unless you
really want to delete all data and start from an empty database.)

---

## Run it by hand (without the all-in-one Docker setup)

Developers can also run each part separately. You need Java 25, Maven,
Node.js 24, and a PostgreSQL database (the quickest way to get the database
alone is `docker compose up -d postgres redis`).

**Backend** — terminal 1:

```bash
cd services/api
mvn spring-boot:run
```

**Customer website** — terminal 2:

```bash
cd apps/customer
Copy-Item .env.example .env   # Windows; on Mac/Linux: cp .env.example .env
npm install
npm run dev
```

**Admin portal** — terminal 3:

```bash
cd apps/admin
Copy-Item .env.example .env   # Windows; on Mac/Linux: cp .env.example .env
npm install
npm run dev
```

The example frontend settings already point at `http://localhost:8080`, so
a fresh copy works as-is. The backend needs the root `.env` values (or the
same variables set in your terminal) — see Step 3 above.

---

## 4. Open the websites

| What | Open this address |
|---|---|
| Customer website (guests) | <http://localhost:5173> |
| Admin / Host portal | <http://localhost:5174> |
| Backend health check (should say `"status":"UP"`) | <http://localhost:8080/actuator/health> |
| API documentation (Swagger) | <http://localhost:8080/swagger-ui.html> |
| Test inbox (only with the `mail` extra) | <http://localhost:8025> |

---

## 5. How to use StayNest

There are three kinds of users. Nobody can sign up as an admin — the first
admin account comes from `ADMIN_EMAIL` / `ADMIN_PASSWORD` in `.env`.

| User | Where | What they do |
|---|---|---|
| **Guest** | Customer website | Searches and books homes, manages trips, writes reviews |
| **Host** | Admin / Host portal | Lists a home, manages its calendar, approves bookings |
| **Admin** | Admin / Host portal | Approves listings, manages users/bookings, refunds, settings |

### As a guest: search and book a home

1. Create an account on the customer website (if you set
   `EMAIL_VERIFICATION_REQUIRED=false`, you can log in right away).
2. On the home page, enter a place, check-in/check-out dates, and how many
   guests, then click **Search**.
3. Narrow the results with filters — price range, facilities, property type.
4. Click a home to see its photos, description, facilities, host info,
   availability calendar, and map.
5. Pick your dates and click **Reserve**. You will see the full price
   breakdown before confirming (nightly rate × nights + fees + taxes).
6. Confirm:
   - **Instant Book** homes confirm immediately.
   - **Request to Book** homes stay "pending" until the host accepts.
7. Pay in the demo checkout, then find your booking under **My Trips**.
   You can cancel there too, and review the home after your stay.

Tip: use the floating **AI Assistant** chat on any page — tell it your
city, budget, or guest count and it suggests real, bookable homes.

### As a host: list your home

1. Log in to the Admin / Host portal and open **My Listings**.
2. Click **Create New Listing** and complete the 6 steps: Basic Info →
   Location → Amenities → Photos → Pricing → Availability.
3. You can **Save as Draft** at any point and finish later.
4. When ready, click **Submit for Review**. An admin checks your listing.
5. You get an email when it is approved, or when changes are requested.
6. Once approved, guests can find and book it. Manage bookings, earnings,
   and blocked dates from the portal's calendar page.

### As an admin: approve a listing

1. Log in to the Admin / Host portal as an admin.
2. Open the **Moderation Queue** (oldest submissions first).
3. Open a listing and check its details, photos, and pricing.
4. Choose one action:
   - **Approve** — the home goes live and becomes searchable.
   - **Reject** — it returns to the host as a draft, with your reason.
   - **Request Changes** — the host is notified what to fix.
5. The same portal also handles users, host applications, bookings,
   refunds, revenue/payout reports, and platform settings (fees, policies).

---

## 6. The settings file (.env) explained

`.env` is where passwords and options live. You only *must* change the
marked lines for a local try; the rest have sensible defaults. The full,
commented list is in [.env.example](.env.example).

**Change before first run**

| Setting | Meaning |
|---|---|
| `POSTGRES_PASSWORD` | Password for the local database |
| `JWT_SECRET` | Long random secret used to sign logins — keep it private |

**Good to know for a first local try**

| Setting | Meaning | Local tip |
|---|---|---|
| `EMAIL_VERIFICATION_REQUIRED` | Must users verify their email before logging in? | `false` = instant access |
| `AI_PROVIDER` | Assistant brain: `demo`, `ollama`, or `openai-compatible` | `demo` needs no key or download |
| `PAYMENTS_DEMO_MODE` | Simulate real payments | Leave `true` until you have real keys |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | Creates the first admin account | Optional; keep private |

**Only needed later** (real emails, real payments, hosted AI): the
`MAIL_*` / `EMAIL_FROM` email settings, `RAZORPAY_*` payment keys
(including the separate `RAZORPAY_WEBHOOK_SECRET` — failed webhooks are
rejected if it is missing), and `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL`
for hosted AI providers.

---

## 7. If something goes wrong

| Problem | Likely cause | Fix |
|---|---|---|
| “JWT_SECRET variable is not set” warning | No `.env` file yet | Copy `.env.example` to `.env` (Step 3) and fill in a secret |
| `docker: command not found` | Docker not installed or not running | Install Docker Desktop, open it, wait until it is running |
| “Port already in use” (8080, 5173, 5432…) | Another program is using that port | Close that program, or stop it with `docker compose down` in its folder |
| Website loads but login/search fails | Backend is not running, or the website points at the wrong address | Open <http://localhost:8080/actuator/health> — it should say `UP`. Frontend `.env` must have `VITE_API_BASE_URL=http://localhost:8080`. Restart the website after changing any `.env` |
| Cannot finish registering (no verification email) | Email verification is on but no mail server is set up | For local use set `EMAIL_VERIFICATION_REQUIRED=false` (and `VITE_EMAIL_VERIFICATION_REQUIRED=false`) and restart. Or start the fake inbox: `docker compose --profile mail up -d`, then open <http://localhost:8025> |
| Backend fails with a Java version error | Java is not version 25 | This project needs **Java 25**. Run `java -version` and `mvn -v` — both should show 25 (Maven uses `JAVA_HOME` if plain `java` shows something older — set your IDE/terminal to JDK 25) |
| Changed a website `.env`, nothing happened | Websites read their `.env` only at start/build | Restart the frontend (`npm run dev` again), or rebuild with Docker: `docker compose --profile web up -d --build` |
| Everything is gone after restarting | Database was deleted | `docker compose down` keeps data; `docker compose down -v` deletes it. Normal `down`/`up` is safe |

Still stuck? Read the error message bottom-to-top — the last lines usually
name the exact file, port, or setting that failed.

---

## 8. Project map

```
Stay-Nest-main/
├── apps/
│   ├── customer/        Customer website (React) — search, book, trips
│   └── admin/           Admin / Host portal (React) — listings, bookings, settings
├── services/
│   └── api/             Backend engine (Java / Spring Boot)
├── docker-compose.yml   One-command startup for everything
├── .env.example         Settings template — copy it to .env (Step 3)
├── DEPLOY.md            Putting StayNest online for real people
├── render.yaml          One-click backend setup for the Render cloud
└── README.md            You are here
```

---

## 9. For developers (optional)

<details>
<summary><b>Tech stack</b></summary>

| Layer | Technology |
|---|---|
| Backend | Java 25, Spring Boot 4.2 (Spring Framework 7, Jackson 3), Spring Data JPA / Hibernate, Liquibase |
| Database & cache | PostgreSQL 18, Redis 8 (search/detail caching + rate limits; in-memory fallback in `dev`) |
| Security & docs | Spring Security 7 + JJWT (access + refresh tokens), SpringDoc OpenAPI 3.2 (Swagger UI) |
| Mapping | MapStruct 1.6+ |
| Frontends | React 19.3, TanStack Router, TanStack Query, React Hook Form + Zod 4, Tailwind CSS 4, Leaflet (customer) |
| Payments / AI | Razorpay (test/demo mode supported), AI concierge (demo / Ollama / OpenAI-compatible) |
| Tooling | Maven, Docker + Docker Compose, GitHub Actions CI |

Prerequisites for hand-run development: Java 25, Maven 3.9+, Node.js 24
(22.12+ also works), Docker + Compose v2.

</details>

<details>
<summary><b>Everyday developer commands</b></summary>

Backend (`services/api`):

```bash
mvn spring-boot:run   # run the API on port 8080
mvn verify            # full test suite (613 tests) + 99% JaCoCo line-coverage gate
```

Frontends (run inside `apps/customer` or `apps/admin`):

```bash
npm install           # first time only
npm run dev           # local development server
npm run lint          # ESLint
npm run test:run      # Vitest, single run (CI)
npm run build         # type-check (tsc -b) + production build
```

Notes: frontend tests are co-located with the code (`*.test.ts(x)` under
`src`), so `npm run build` also type-checks them — no backend needed.
Coverage reports land in `services/api/target/site/jacoco`. The same
checks run in GitHub Actions (`.github/workflows/ci.yml`) on every push
to `main` and every pull request.

</details>

<details>
<summary><b>API reference (short version — full docs in Swagger UI)</b></summary>

OpenAPI/Swagger UI: <http://localhost:8080/swagger-ui.html>
(OpenAPI JSON: <http://localhost:8080/v3/api-docs>). No login is needed to
browse the docs. Every response uses one wrapper shape:

```json
{ "success": true, "message": "Operation successful", "data": {},
  "timestamp": "2026-06-12T10:00:00Z", "path": "/api/v1/properties" }
```

| Area | Base path | Everyday calls |
|---|---|---|
| Auth | `/api/v1/auth` | `POST /register`, `POST /login`, `POST /refresh`, `POST /logout`, `GET /verify-email`, `POST /forgot-password`, `POST /reset-password` |
| Properties | `/api/v1/properties` | `GET /` (search), `GET /{id}`, `POST /` + `PUT /{id}` (host), `PATCH /{id}/submit`, `GET /my-listings`, `GET/POST /{id}/availability[/block]` |
| Bookings | `/api/v1/bookings` | `POST /`, `GET /my-trips`, `GET /host-bookings`, `GET /{id}`, `PATCH /{id}/confirm`, `PATCH /{id}/cancel` |
| Admin | `/api/v1/admin` | `GET /listings/pending`, `PATCH /listings/{id}/approve` \| `reject` \| `suspend`, `PATCH /bookings/{id}/refund`, `GET /config`, `PUT /config/{key}` |
| Payments | `/api/v1/payments` | `POST /orders`, `POST /verify`, `POST /refund` (all support `Idempotency-Key`) |
| AI chat | `/api/v1/ai` | `POST /chat` — authenticated, rate-limited (20/min default) |

</details>

<details>
<summary><b>How sign-in security works</b></summary>

- The short-lived **access token** (15 min) stays only in the web page's
  memory — never in browser storage.
- The long-lived **refresh token** (7 days) is an HttpOnly cookie that
  JavaScript cannot read. Only a secure hash of it is stored in the
  database, and it rotates on every use; replaying an old one revokes the
  whole session family.
- Refresh/logout also use a double-submit CSRF token (`XSRF-TOKEN` cookie
  + `X-XSRF-TOKEN` header; bootstrap via `GET /api/v1/auth/csrf`).
- Login, register, password reset, OTP, and refresh attempts are
  rate-limited per window (Redis-backed; exceeding a limit returns `429`).
- For single-domain HTTPS deployments, `CSRF_COOKIE_HOST_PREFIX=true` plus
  `VITE_CSRF_COOKIE_NAME=__Host-XSRF-TOKEN` enables the hardened
  `__Host-` cookie. Keep it **off** for the cross-site Vercel → Render
  setup. See [DEPLOY.md](DEPLOY.md).

</details>

<details>
<summary><b>How payments work</b></summary>

```
CREATED ──► PAID ──► REFUNDED
   └──► FAILED ──► (retry reuses the same row, back to CREATED)
```

- A booking becomes `CONFIRMED` when the host approves it (or instantly
  for Instant Book). Payment follows confirmation — it does not confirm it.
- The amount is always computed server-side from the booking; clients send
  only a `bookingId` and any amount they add is ignored.
- One booking has exactly one payment row (unique index); a failed payment
  can be retried on the same row.
- Success requires a verified Razorpay signature; webhooks are verified
  with the separate `RAZORPAY_WEBHOOK_SECRET`, de-duplicated, and applied
  idempotently. Refunds cannot exceed what was paid (minus prior refunds).
- `Idempotency-Key` is supported on order/verify/refund so retries never
  double-charge. With `PAYMENTS_DEMO_MODE=true` the whole flow runs
  locally with no keys.

</details>

<details>
<summary><b>AI concierge providers</b></summary>

`AI_PROVIDER` selects the assistant's brain; property suggestions always
come from the real search, and any provider failure falls back to demo
answers instead of showing an error.

| Provider | Behaviour |
|---|---|
| `demo` | Built-in template answers. No key, no cost, works offline |
| `ollama` | Local model, free and private. Easiest with Docker: `docker compose --profile ai up -d`, then `docker compose exec ollama ollama pull llama3.2:3b` |
| `openai-compatible` | Hosted LLM via `AI_BASE_URL` + `AI_API_KEY` + `AI_MODEL` |

</details>

<details>
<summary><b>Putting StayNest online</b></summary>

Free-tier target setup: frontends on **Vercel**, backend on **Render**
(one-click via [render.yaml](render.yaml)), database on **Supabase**,
Redis via Render Key Value (provisioned by the Blueprint). Full
step-by-step instructions — accounts, exact values to paste, deployment
order, verification checklist, and the single-server Docker alternative —
are in [DEPLOY.md](DEPLOY.md).

</details>

---

<div align="center">

**Start with [Step 3](#3-run-staynest-on-your-computer-easiest-way), open the
[customer website](http://localhost:5173), and book your first stay.**

</div>
