# RentEase (React version)

RentEase connects **property owners**, **tenants**, **property managers**, and **administrators** in one web app. Owners list properties and units (for rent or rent-to-own), tenants sign up with a referral code and apply for rentals, owners approve applications, and rent is billed on each unit's payment terms and paid through GCash, check, bank, or cash.

**Live:** https://reactjs-rentease.onrender.com (Render), with its data in **Supabase** (PostgreSQL).

The whole project is JavaScript: a **React single-page app** in `frontend/` talks to a **Node.js + Express JSON API** in `backend/`. (It started as a Django app; the API keeps the same endpoints, validation rules, and rent billing.)

| Layer | Technology |
|---|---|
| Frontend | **React 19** + **React Router**, built with **Vite** (`frontend/`) |
| Styling | **Tailwind CSS v4** plus the original RentEase stylesheet, light and dark theme |
| Backend | **Node.js** + **Express 5**, JSON API under `/api/` (`backend/`) |
| Database | Local **SQLite** file (built into Node), or **PostgreSQL** on **Supabase** when `DATABASE_URL` is set |
| Authentication | Session cookie with CSRF protection; passwords hashed with PBKDF2-SHA256 |

## Project layout

```
backend/            Node.js API (Express)
  src/routes/       every /api endpoint, one file per area (see "Who owns what" below)
  src/billing.js    monthly rent charges and balances
  src/leases.js     creating leases on approval
  src/gcash.js      GCashGateway (sandbox online payments)
  src/notifications.js  in-app notifications and rent reminders
  src/referrals.js     referral codes (needed to sign up)
  src/bootstrap.js     admin account from ADMIN_USERNAME / ADMIN_EMAIL / ADMIN_PASSWORD
  src/db.js         SQLite or PostgreSQL (Supabase) connection
  src/schema.js     database tables
  src/lib/          sessions + CSRF, form validation, passwords, uploads
  scripts/          seed.js (demo data), create-admin.js, db-check.js (connection check)
  test/             API tests (node --test)
frontend/           React app
  src/pages/        one component per page (auth, dashboards, tenant/, owner/, admin/, Notifications, Receipt, Statement)
  src/components/   layout, sidebar, form fields, badges, tables
  src/lib/api.js    fetch wrapper (sends the CSRF token)
```

### Who owns what (team split)

| Member | Area | Backend | Frontend pages |
|---|---|---|---|
| 1: Properties | Property, Unit, Expense, FinancialReport | `routes/properties.js`, `routes/finances.js` | `owner/PropertyList`, `PropertyManage`, `PropertyForm`, `UnitForm`, `Finances`, `tenant/Browse`, `PropertyDetail` |
| 2: Applications & Leases | RentalApplication, Lease, user & role management | `routes/properties.js` (applications), `routes/leases.js`, `leases.js`, `routes/admin.js` | `owner/OwnerApplications`, `tenant/MyApplications`, `EditApplication`, `components/lease.jsx`, `admin/` |
| 3: Payments & Notifications | Payment, GCashGateway, Notification | `routes/payments.js`, `routes/gcash.js`, `gcash.js`, `billing.js`, `routes/notifications.js`, `notifications.js` | `tenant/TenantPayments`, `GCashPay`, `OnlinePay`, `Checkout`, `Receipt`, `Notifications`, `owner/OwnerPayments`, `OwnerTenancy` |

## Running it locally

You need **Node.js 22.13 or newer** (nothing else: the database is built in).

**Quick start (Windows):** double-click `run.bat`. It installs everything the first time, starts both servers, and opens http://localhost:5173/.

**Manually:**

```bash
# 1. Backend (terminal 1)
cd backend
npm install
npm run seed          # optional: demo accounts and sample properties
npm start             # http://127.0.0.1:8000  (npm run dev restarts on code changes)

# 2. Frontend (terminal 2)
cd frontend
npm install
npm run dev           # http://localhost:5173
```

Open **http://localhost:5173/**. The Vite dev server forwards `/api` and `/media` to the API, so the browser sees one site and the session cookie just works.

Demo accounts (after `npm run seed`): `admin`, `owner`, `manager` (manages Cebu City Residences), `tenant`, all with password `RentEase@2026`. To create your own admin instead, run `npm run create-admin` in `backend/`.

### Useful commands (in `backend/`)

| Command | What it does |
|---|---|
| `npm start` | Run the API (`npm run dev` restarts it when code changes) |
| `npm test` | Run all the tests |
| `npm run db:check` | Check the database connection: which database, tables, accounts, and Row Level Security. Never prints the password |
| `npm run seed` | Create demo accounts and sample properties (skips what already exists) |
| `npm run create-admin` | Create an admin account from the command line |

### Settings

Copy `backend/.env.example` to `backend/.env` to customize the backend settings. For local development, leave `DATABASE_URL` unset to use `backend/rentease.sqlite3`. Never commit `backend/.env`; it's in `.gitignore`.

### Connect to Supabase

1. In your Supabase project, open **Connect** and copy the **Session pooler** PostgreSQL URI (host ending in `pooler.supabase.com`). Don't use the **Direct connection** (`db.<project>.supabase.co`) for Render: it's IPv6-only and Render can't reach it. You don't need to link GitHub or enable the Data API in Supabase. [Supabase connection options](https://supabase.com/docs/guides/database/connecting-to-postgres)
2. Set `DATABASE_URL` in `backend/.env` (local) and in **Render → Environment** (live). Replace `[YOUR-PASSWORD]` with the database password (no brackets) and percent-encode reserved characters in it, such as `@` as `%40`. Keep this URI out of Git.
3. Start the API (`npm start` locally, or **Save, rebuild, and deploy** on Render). It creates or upgrades the RentEase tables on startup; there's nothing to set up by hand in Supabase. The Render log shows `database: PostgreSQL (DATABASE_URL)`.
4. Check it with `npm run db:check`, or in **Supabase → Table Editor** (you should see `users`, `properties`, `leases`, `payments`, and the rest). `npm run create-admin` and `npm run seed` also use the configured database.

Remote connections are always encrypted (TLS). Supabase's pooler uses its own certificate authority, which Node doesn't know, so by default the certificate isn't checked against public CAs (otherwise every connection fails with "self-signed certificate in certificate chain"). For full verification, download the CA certificate from Supabase (Project Settings > Database > SSL) and either set `DATABASE_CA_CERT` to its contents (easiest on Render) or put `sslmode=verify-full` and `sslrootcert=<file>` in the URI. Existing SQLite records need an explicit import to move to Supabase. [Supabase SSL setup](https://supabase.com/docs/guides/database/connecting-to-postgres#ssl)

### One server instead of two

`npm run build` in `frontend/` writes the app to `frontend/dist/`. Then `npm start` in `backend/` serves the React app itself at http://127.0.0.1:8000/ (any page URL returns the app).

### Deploying on Render

Create a **Web Service** from this repository with these settings:

| Setting | Value |
|---|---|
| Root Directory | *(leave empty)* |
| Build Command | `npm run build` |
| Start Command | `npm start` |

The build installs both apps and builds the React app; the API then serves it at your `onrender.com` address. On Render the server listens on all interfaces, trusts Render's HTTPS proxy, and marks cookies Secure by itself.

Environment variables:

- `DATABASE_URL` (required for real use): the Supabase **Session pooler** connection string (see *Connect to Supabase*). **Without it, data lives in a SQLite file that Render erases on every deploy and restart.** Uploaded images (profile photos, GCash QR codes, receipt screenshots) need `SUPABASE_URL` and `SUPABASE_SERVICE_KEY` too (below); without them they are saved on Render's disk and erased on every restart.
- `SUPABASE_URL` and `SUPABASE_SERVICE_KEY` (required for images): from Supabase **Project Settings > API Keys** (the project URL and the **secret / service_role** key). Images then go to a private Supabase Storage bucket, `rentease-media`, which the app creates on first upload (change the name with `SUPABASE_BUCKET`). Keep the secret key out of Git.
- `ADMIN_USERNAME`, `ADMIN_EMAIL`, `ADMIN_PASSWORD` (recommended): on every start, creates that admin account if it's missing, or sets its password if it exists (so it also recovers a locked-out admin). The password must pass the normal password rules; the log says what happened.
- `SEED_DEMO_DATA=true` (optional): create the demo accounts and properties on startup (Render's free plan has no shell for `npm run seed`). Also set `DEMO_PASSWORD` to something private, or anyone who reads this README can sign in as `admin`.
- Don't set `PORT`, `HOST`, `COOKIE_SECURE`, or `TRUST_PROXY` on Render; the app sets them correctly by itself there.

To try the Render build locally, stop the dev servers first: on Windows, `npm ci` can't replace `node_modules` while they're running.

### Tests

```bash
cd backend
npm test
```

Set `TEST_POSTGRES_URL` to a blank, disposable PostgreSQL database before running the suite to include the PostgreSQL startup test.

The suite covers registration with referral codes, sign-in (including CSRF), role access, property managers, browsing and applying, owner property/unit/application management, leases, rent billing, GCash online and manual payments, receipts, expenses and financial reports, notifications, uploads, and user management. [`test/security.test.js`](backend/test/security.test.js) tries 14 common attacks on the app (admin pages, changing IDs in URLs, negative amounts, faked payments, double-submits, password guessing, script injection, fake uploads, SQL injection, and more) and checks that each one fails.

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
- **Pay online with GCash**: choose an amount, pay on the checkout screen, and the payment counts immediately with a printable official receipt. This runs in **sandbox (test) mode**: no real money moves. Real GCash payments need a merchant account with a provider such as PayMongo; `src/gcash.js` is where it would plug in.
- **Already sent GCash?** Submit the 13-digit reference number (and optionally a screenshot) for the owner to confirm. Pending submissions can be cancelled.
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

All endpoints are under `/api/`, in [`backend/src/routes/`](backend/src/routes/). Errors from form validation come back as `400 {"message": "...", "errors": {"field": ["..."]}}`.


_Last updated: December 2026._
