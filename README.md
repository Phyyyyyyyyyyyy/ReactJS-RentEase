# RentEase

RentEase connects **property owners**, **tenants**, **property managers**, and **administrators** in one web app. Owners list properties and units (for rent or rent-to-own), tenants sign up with a referral code and apply for rentals, owners approve applications, and rent is billed on each unit's payment terms and paid through GCash, check, bank, or cash.

**Live:** https://reactjs-rentease.onrender.com (Render), with its data in **Supabase** (PostgreSQL).

A **React single-page app** in `frontend/` talks to a **Spring Boot (Java) JSON API** in `backend-java/`, with the data in **PostgreSQL** on **Supabase**. (It started as a Django app, then a Node.js API; the Java API keeps the same endpoints, JSON, validation rules, rent billing, and database tables, so existing data and sign-ins carry over.)

| Layer | Technology |
|---|---|
| Frontend | **React 19** + **React Router**, built with **Vite** (`frontend/`) |
| Styling | **Tailwind CSS v4** plus the RentEase stylesheet, light and dark theme |
| Backend | **Java 21** + **Spring Boot 4** (Spring MVC, JdbcTemplate), JSON API under `/api/` (`backend-java/`) |
| Database | **PostgreSQL** on **Supabase** when `DATABASE_URL` is set; otherwise a local PostgreSQL the API starts by itself (nothing to install) |
| Authentication | Session cookie with CSRF protection; passwords hashed with PBKDF2-SHA256 |

## Project layout

```
backend-java/                 Spring Boot API (package com.rentease under src/main/java)
  api/                        every /api endpoint, one controller per area (see "Who owns what" below)
  domain/Billing.java         rent charges and balances
  domain/Leases.java          creating leases on approval
  domain/Notifications.java   in-app notifications and rent reminders
  domain/Referrals.java       referral codes (needed to sign up)
  domain/Bootstrap.java       admin account from ADMIN_USERNAME / ADMIN_EMAIL / ADMIN_PASSWORD
  domain/Seed.java            demo data (SEED_DEMO_DATA=true)
  config/                     settings (.env), database connection (Supabase or local PostgreSQL)
  db/Schema.java              database tables, created or upgraded on startup
  auth/, http/                sessions + CSRF, roles, form validation, rate limits, errors
  media/                      uploaded images (local folder or private Supabase Storage bucket)
  web/SpaController.java      serves the built React app with its Content-Security-Policy
  src/test/                   API tests (JUnit, against a real local PostgreSQL)
frontend/                     React app
  src/pages/        one component per page (auth, dashboards, tenant/, owner/, admin/, Notifications, Receipt, Statement)
  src/components/   layout, sidebar, form fields, badges, tables
  src/lib/api.js    fetch wrapper (sends the CSRF token)
```

### Who owns what (team split)

| Member | Area | Backend | Frontend pages |
|---|---|---|---|
| 1: Properties | Property, Unit, Expense, FinancialReport | `api/PropertiesController`, `api/FinancesController` | `owner/PropertyList`, `PropertyManage`, `PropertyForm`, `UnitForm`, `Finances`, `tenant/Browse`, `PropertyDetail` |
| 2: Applications & Leases | RentalApplication, Lease, user & role management | `api/PropertiesController` (applications), `api/LeasesController`, `domain/Leases`, `api/AdminController` | `owner/OwnerApplications`, `tenant/MyApplications`, `EditApplication`, `components/lease.jsx`, `admin/` |
| 3: Payments & Notifications | Payment, Notification | `api/PaymentsController`, `api/ReceiptsController`, `api/StatementsController`, `domain/Billing`, `api/NotificationsController`, `domain/Notifications` | `tenant/TenantPayments`, `GCashPay`, `Receipt`, `Notifications`, `owner/OwnerPayments`, `OwnerTenancy` |

## Running it locally

You need **Java 21** (`winget install EclipseAdoptium.Temurin.21.JDK`) for the API and **Node.js 22.13 or newer** for the React dev server. Maven comes with the project (`mvnw`), and the local database is built in, so there's nothing else to install.

**Quick start (Windows):** double-click `run.bat`. It starts the API and the React dev server and opens http://localhost:5173/. The first start downloads Maven and the libraries it needs, which takes a few minutes. With no `DATABASE_URL` set, it also creates the demo accounts below.

**Manually:**

```bash
# 1. API (terminal 1)
cd backend-java
./mvnw spring-boot:run        # http://127.0.0.1:8000  (mvnw.cmd on Windows PowerShell or cmd)

# 2. Frontend (terminal 2)
cd frontend
npm install
npm run dev                   # http://localhost:5173
```

Open **http://localhost:5173/**. The Vite dev server forwards `/api` and `/media` to the API, so the browser sees one site and the session cookie just works.

Demo accounts (created when `SEED_DEMO_DATA=true`, which `run.bat` turns on for the local database): `admin`, `owner`, `manager` (manages Cebu City Residences), `tenant`, all with password `RentEase@2026`. To create your own admin instead, set `ADMIN_USERNAME`, `ADMIN_EMAIL`, and `ADMIN_PASSWORD` (see *Settings*); the API creates that account when it starts.

### Useful commands (in `backend-java/`)

| Command | What it does |
|---|---|
| `./mvnw spring-boot:run` | Run the API |
| `./mvnw test` | Run all the tests (they start their own throwaway PostgreSQL) |
| `./mvnw package` | Build `target/rentease-api.jar` (run it with `java -jar target/rentease-api.jar`) |

The startup log says which database is in use (`database: PostgreSQL (DATABASE_URL)` or the local one) and what the admin and demo-data settings did.

### Settings

Copy `backend-java/.env.example` to `backend-java/.env` to change the API's settings. Real environment variables win over the file. Leave `DATABASE_URL` unset to use the local PostgreSQL in `backend-java/data/`; **if `backend-java/.env` sets `DATABASE_URL`, local runs read and write that database**, live data included. Never commit `backend-java/.env`; it's in `.gitignore`.

### Connect to Supabase

1. In your Supabase project, open **Connect** and copy the **Session pooler** PostgreSQL URI (host ending in `pooler.supabase.com`). Don't use the **Direct connection** (`db.<project>.supabase.co`) for Render: it's IPv6-only and Render can't reach it. You don't need to link GitHub or enable the Data API in Supabase. [Supabase connection options](https://supabase.com/docs/guides/database/connecting-to-postgres)
2. Set `DATABASE_URL` in `backend-java/.env` (local) and in **Render → Environment** (live). Replace `[YOUR-PASSWORD]` with the database password (no brackets) and percent-encode reserved characters in it, such as `@` as `%40`. Keep this URI out of Git.
3. Start the API (`run.bat` or `./mvnw spring-boot:run` locally, or **Save, rebuild, and deploy** on Render). It creates or upgrades the RentEase tables on startup; there's nothing to set up by hand in Supabase. The log shows `database: PostgreSQL (DATABASE_URL)`.
4. Check it in **Supabase → Table Editor**: you should see `users`, `properties`, `leases`, `payments`, and the rest.

Remote connections are always encrypted (TLS). Supabase's pooler uses its own certificate authority, so by default the certificate isn't checked against public CAs (otherwise every connection fails with "self-signed certificate"). For full verification, download the CA certificate from Supabase (Project Settings > Database > SSL) and either set `DATABASE_CA_CERT` to its contents (easiest on Render) or put `sslmode=verify-full` and `sslrootcert=<file>` in the URI. On the transaction pooler (port 6543) the API turns off server-side prepared statements by itself. [Supabase SSL setup](https://supabase.com/docs/guides/database/connecting-to-postgres#ssl)

### One server instead of two

`npm run build` in `frontend/` writes the app to `frontend/dist/`. The API then serves the React app itself at http://127.0.0.1:8000/ (any page URL returns the app), with a Content-Security-Policy that allows only the site's own scripts.

### Deploying on Render

The repository has a `Dockerfile` that builds the React app and the API and runs both as one service. Create a **Web Service** from this repository with **Runtime: Docker** (Render finds the `Dockerfile` at the root; leave Root Directory, Build Command, and Start Command empty). To switch an existing Node service, change its runtime to Docker in **Settings**, or create a new Docker service with the same environment variables.

The app serves the React app and the API at your `onrender.com` address. On Render the server listens on all interfaces, trusts Render's HTTPS proxy, and marks cookies Secure by itself.

Environment variables:

- `DATABASE_URL` (required for real use): the Supabase **Session pooler** connection string (see *Connect to Supabase*). **Without it, data lives in a local PostgreSQL inside the container, which Render erases on every deploy and restart.** Uploaded images (profile photos, GCash QR codes, receipt screenshots) need `SUPABASE_URL` and `SUPABASE_SERVICE_KEY` too (below); without them they are saved on Render's disk and erased on every restart.
- `SUPABASE_URL` and `SUPABASE_SERVICE_KEY` (required for images): from Supabase **Project Settings > API Keys** (the project URL and a **secret key**, `sb_secret_...`, or the legacy **service_role** key; `SUPABASE_SECRET_KEY` works as the name too). Images then go to a private Supabase Storage bucket, `rentease-media`, which the app creates on first upload (change the name with `SUPABASE_BUCKET`). Keep the secret key out of Git.
- `ADMIN_USERNAME`, `ADMIN_EMAIL`, `ADMIN_PASSWORD` (recommended): on every start, creates that admin account if it's missing, or sets its password if it exists (so it also recovers a locked-out admin). The password must pass the normal password rules; the log says what happened.
- `SEED_DEMO_DATA=true` (optional): create the demo accounts and properties on startup. Also set `DEMO_PASSWORD` to something private, or anyone who reads this README can sign in as `admin`.
- Don't set `PORT`, `HOST`, `COOKIE_SECURE`, or `TRUST_PROXY` on Render; the app sets them correctly by itself there.

To try the production build locally without Docker: `npm run build` in `frontend/`, `./mvnw package` in `backend-java/`, then `java -jar backend-java/target/rentease-api.jar` from the repository root, and open http://127.0.0.1:8000/.

### Tests

```bash
cd backend-java
./mvnw test
```

The tests start their own throwaway PostgreSQL and never read `backend-java/.env`, so they can't touch the live database.

The suite covers registration with referral codes, sign-in (including CSRF), role access, property managers, browsing and applying, owner property/unit/application management, leases, rent billing, GCash payments (submitted by tenants, confirmed by owners), receipts, expenses and financial reports, notifications, uploads (local and Supabase Storage), database setup, and user management. [`SecurityTest`](backend-java/src/test/java/com/rentease/SecurityTest.java) tries 14 common attacks on the app (admin pages, changing IDs in URLs, negative amounts, faked payments, double-submits, password guessing, script injection, fake uploads, SQL injection, and more) and checks that each one fails.

## Features

### Accounts
- **Register** with a **referral code** from an admin. The code decides the account type (Tenant, Property Owner, or Property Manager), so nobody can pick their own role; a link like `/register?code=K7QX-M2PA` fills the code in. Wrong codes are rate-limited. Admin accounts are only created by an admin. All fields required, unique username and email, password rules (length, common passwords, all-numeric, too similar to your name), passwords stored as PBKDF2 hashes.
- **Sign in** with username or email. **Sign out** from the sidebar or top bar.
- **Role-based dashboards**: each role sees its own dashboard and sidebar. Opening another role's page sends you back to your own dashboard with an error message. Signed-out visitors go to the login page and come back after signing in.
- **Profile**: view and edit your name, email, contact number, and photo. Owners also set their GCash number, account name, and QR code.

### Admins
- **Users & Access**: search and filter all accounts, create accounts with any role, change roles, reset passwords, and deactivate accounts (which signs the person out). Admins can't remove their own Admin role or deactivate themselves.
- **Referral codes**: generate random codes or type a custom one, each for one role, with an optional label. Copy the code or its sign-up link, see how many accounts each code created, and disable codes (or delete unused ones).

### Tenants
- **Browse** properties that have a vacant unit; search by name, address, or city and filter by type and maximum rent.
- **Apply** for a vacant unit with an optional move-in date and message. No past dates, no occupied units, one pending application per unit.
- **My Applications** with status tabs; edit or withdraw while pending.
- **Rent & Payments**: balance, overdue months, credit, history, and the lease (dates, rent, payment terms, deposit; contract price and term for rent-to-own).
- **Statement of account**: every confirmed payment with date, description, amount, and mode, plus total paid (and remaining balance for rent-to-own). Printable, or download as CSV.
- **Pay with GCash**: send the rent to the owner's GCash number or QR code shown in the app, then submit the 13-digit reference number (and optionally a screenshot). It counts once the owner confirms it, with a printable official receipt. Pending submissions can be cancelled.
- **Notifications** (bell in the top bar): application results, payment confirmations, lease changes, and rent reminders (due within 5 days, and monthly while overdue).

### Property owners
- **My Properties**: add, edit, and delete properties (no duplicates at the same address) and their units (unique names, rent above zero, Vacant/Occupied). **Assign a Property Manager** to a property.
- **Rent or rent-to-own, per unit**: a rent-to-own unit has a contract price, term in years, interest rate (recorded for reference), reservation fee, and a monthly payment the owner sets. Remaining balance = contract price − everything paid.
- **Payment terms, per unit**: monthly, or every 2–12 months. Each bill covers that many months at the monthly rate (e.g. ₱20,000/month every 2 months = ₱40,000 every 2 months).
- **Applications**: approve or reject. Approving creates a lease from the unit's terms (12 months for rent; the full term for rent-to-own), marks the unit occupied, and rejects the other pending applications for it. A lease keeps the terms it was approved with, even if the unit changes later.
- **Leases**: renew (new end date, optionally a new rent for months not billed yet), terminate (rent stops after this month and the unit becomes vacant), and set the deposit.
- **Rent Payments**: confirm or reject tenants' GCash payments, record payments yourself (they count immediately): what it's for (rent, reservation, other) and the mode (cash, check deposit, online bank deposit, GCash, bank transfer, other) with a check/reference number and any past date. "Mark paid" shortcuts per bill, void mistakes, print receipts, and open each tenant's **statement of account**.
- **Finances**: record expenses per property (repairs, utilities, taxes...), and see rent received, expenses, and net income per property for any period, with CSV export.
- **Notifications** for new applications and GCash payments to confirm.

### Property managers
- See the properties owners assigned to them (view only), review their applications, confirm their payments, and renew or terminate their leases. Owners keep full control; managers can't edit properties, units, or finances.

### Rent billing
Once approved, the tenant is billed from the lease start (move-in, never before approval) to its end date, while the unit is occupied: one bill per payment period (every month, or every 2–12 months), each covering that many months at the lease's monthly rate. A lease's last bill only covers the months left, and a 12-month lease starting mid-month gets 12 bills, not 13. Each bill is due on the last day of its first month. A terminated or expired lease stops billing. Confirmed payments are applied to the oldest unpaid bill first; anything extra becomes credit for future bills. Reservation payments count toward a rent-to-own contract price but not toward the regular bills.

### Security
- Every API query is filtered by the signed-in user, so other people's records return 404.
- Role checks on every endpoint (401 when signed out, 403 for the wrong role).
- CSRF is checked on every request that changes data, including sign-in and registration.
- Sign-in is cut off for 15 minutes after 10 wrong passwords for an account (or 50 from one address), and one address can create at most 10 accounts an hour. When deployed behind a proxy, set `TRUST_PROXY=1`.
- Money amounts must be positive, so negative amounts and "-1 items" tricks are refused. Requests sent at the same moment (double-submits) can only succeed once.
- The built React page sends a Content-Security-Policy, so the browser only runs the site's own scripts.
- Session tokens are stored only as SHA-256 hashes, and uploads must be real images (checked from the file contents).
- On Supabase, startup enables Row Level Security on RentEase tables and revokes Data API roles' privileges on those tables and their sequences.

## API overview

All endpoints are under `/api/`, in [`backend-java/src/main/java/com/rentease/api/`](backend-java/src/main/java/com/rentease/api/). Errors from form validation come back as `400 {"message": "...", "errors": {"field": ["..."]}}`.


_Last updated: December 2026._
