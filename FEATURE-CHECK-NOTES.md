# RentEase: feature check and usability notes (3 Dec 2026)

Every claim in the README's **Features** section was checked against the running app, clicking through it as each role: admin, owner, manager, and two tenants.

**How it was tested**
- **Local copy, same code as live.** I ran a local copy of `main` at `5fb1d83` with a throwaway SQLite database and the demo accounts. Uploads were saved to a scratch folder, and the live database and Supabase were never touched.
  - The live site serves the same frontend bundle (`index-CT6sGJkw.js`), so it runs the same code I clicked through.
- **Live site, read-only.** On https://reactjs-rentease.onrender.com I only made signed-out requests and checked headers. Nothing was changed.
- **Backend tests.** `npm test` gave 222 passed, 0 failed, 1 skipped (the Postgres test, which needs `TEST_POSTGRES_URL`).

Key: ✅ works as advertised · ⚠️ works, with a caveat · ❌ missing or broken

---

## ⚠️ Safety first: local runs can still hit the live database

The handoff says to start the backend with `DATABASE_URL=` (empty) to use SQLite. **That only works in Git Bash.**

- In PowerShell, `$env:DATABASE_URL = ''` *deletes* the variable, and cmd's `set DATABASE_URL=` does the same.
- `config.js` then loads `backend/.env`, which still has the live Supabase URL. A "local" run would read and write real tenant data.
- I verified this directly: after `$env:DATABASE_URL = ''` in PowerShell, the variable was unset, and once `.env` loaded it had a value.

**Safer options:**
1. Remove or comment out `DATABASE_URL` in `backend/.env`, and keep the live value only in Render.
2. Or add an explicit switch, for example `USE_SQLITE=1`, that `config.js` checks before reading `DATABASE_URL`.

---

## Feature checklist

### Accounts
| Feature | Result | Notes |
|---|---|---|
| Register with a referral code, which decides the role; `/register?code=` fills it in | ✅ | A disabled code is refused. A lowercase code works. A code for Tenant made a Tenant even with the username "owner2". |
| Wrong codes are rate-limited | ✅ | Covered by tests only (`referrals.test.js:73`). |
| All fields required; unique username and email; password rules | ✅ | Duplicate email, "too common", "entirely numeric" and "too similar to the email" were all caught. |
| Sign in with username or email; sign out | ✅ | |
| Role-based dashboards; another role's page sends you back with an error | ✅ | "You do not have permission to open that page." |
| Signed-out visitors go to login and come back afterwards | ✅ | `/login?next=…` works. |
| Profile edit, plus the owner's GCash number, name and QR | ✅ | A fake image (a text file renamed to `.png`) is refused. The QR then shows on the tenant's payment page. |

### Admins
| Feature | Result | Notes |
|---|---|---|
| Search and filter users; create any role | ✅ | |
| Change role, reset password, deactivate (which signs the person out) | ✅ | The deactivated user can't sign in. After reactivating, the new password and new role worked. |
| Can't remove own Admin role or deactivate self | ✅ | Enforced by the server (`routes/admin.js:99-100`), not just hidden. |
| Referral codes: random or custom, label, copy code or link, accounts count, disable/enable, delete unused | ✅ | A duplicate custom code is refused. A used code offers only Disable. The copy buttons exist, but I didn't check the clipboard. |

### Tenants
| Feature | Result | Notes |
|---|---|---|
| Browse vacant properties; search; filter by type and max rent | ✅ | |
| Apply: optional move-in date and message; no past dates; one pending application per unit | ✅ | A past date is refused. The unit is greyed out with a "You applied" badge. |
| My Applications status tabs; edit or withdraw while pending | ✅ | |
| Rent & Payments: balance, credit, bills, history, lease details | ⚠️ | Works, but the intro text says rent is billed **every month** for everyone (see "Doc and app don't match"). The rent-to-own remaining balance appears only on the statement. |
| Statement of account: confirmed payments, total, remaining balance (rent-to-own), print, CSV | ✅ | Showed "₱1,198,000 of ₱1,200,000". I didn't click Print or CSV (downloads and print dialogs). |
| **Pay online with GCash (sandbox), counts immediately, with receipt** | ✅ removed | No button led to it, but the hidden pages still worked when you typed the URL, on the live site too: a tenant could mark rent as paid with no money moving. **Now removed** (see "Doc and app don't match"). |
| Already sent GCash? Submit the 13-digit reference and an optional screenshot; cancel while pending | ✅ | A 12-digit reference and a reused reference are both refused. |
| Notifications: application result, payment confirmed or rejected, lease changes | ✅ | All arrived. Rent reminders are covered by tests only (`notifications.test.js:77,88`). |

### Property owners
| Feature | Result | Notes |
|---|---|---|
| Add, edit and delete properties | ✅ | Delete is blocked when there are lease or payment records, with a helpful message. |
| "No duplicates at the same address" | ⚠️ | The code only blocks the **same name** at the same address. A different name at the same address is allowed. |
| Units: unique names, rent above zero, Vacant/Occupied | ✅ | |
| Assign a Property Manager | ✅ | |
| Rent-to-own unit: contract price, term, interest, reservation fee, monthly payment | ✅ | |
| Payment terms every 2–12 months; bill = months × rate | ✅ | ₱20,000/month every 2 months gives ₱40,000. |
| Approve: creates the lease, marks the unit occupied, rejects other pending applications | ✅ | The rejected tenant is notified. |
| Leases: renew (new end date and rent), terminate, deposit | ✅ | After terminating, the unit is Vacant again. |
| Rent Payments: confirm or reject GCash; record payments (for, mode, reference, past date); Mark paid; void; receipts; statement | ✅ | A negative amount is refused by the server. Void keeps an audit row. |
| Finances: expenses per property, report for any period, CSV | ✅ | The monthly chart didn't refresh after expense changes; that's now fixed (see Bugs). |
| Notifications for new applications | ✅ | |

### Property managers
| Feature | Result | Notes |
|---|---|---|
| See only assigned properties, view-only | ✅ | No edit controls. The edit page and Finances are blocked. |
| Review applications, confirm payments, renew or terminate leases | ✅ | |

### Security (README section)
| Claim | Result | Notes |
|---|---|---|
| Other people's records return 404 | ✅ | A second owner got 404 on another owner's property and tenancy, in both the UI and the API. |
| 401 when signed out, 403 for the wrong role | ✅ | Checked locally and on the live site. |
| CSRF, sign-in lockout, sign-up limits, double-submit | ✅ | Covered by passing tests (`security.test.js`). Not tested by hand. |
| Money amounts must be positive | ✅ | |
| Content-Security-Policy on the built page | ✅ | Locally and live: `script-src 'self'` plus one hash. |
| Uploads must be real images | ✅ | |
| Row Level Security on Supabase | — | Not checked, because that needs access to the live database. |

---

## Bugs

All five are **fixed** (not yet committed). Backend tests: 222 passed, 0 failed, 1 skipped. Each fix was rechecked in the browser on the local test server.

1. ✅ **The monthly chart doesn't update after adding or deleting an expense.** It shows correct data only after a page reload. `Finances.jsx:87` renders `<MonthlyChart />` once with no way to refresh it.
   - *Fixed:* `Finances.jsx` counts expense changes and passes the count to `MonthlyChart`, which fetches again when it goes up. The 6/12 toggle and table view are kept.
   - *Checked:* December went from expenses ₱0 to ₱1,234 and back to ₱0 without a reload.
2. ✅ **The "Advance credit" caption contradicts the amount.** The card showed ₱10,000 with the caption "nothing paid ahead". `OwnerTenancy.jsx:100` only counts *whole billing periods* covered, so any credit smaller than one bill reads as "nothing".
   - *Fixed:* a credit under one month now says "less than a month, goes toward the next bill" (owner) or "…your next bill" (tenant, `TenantPayments.jsx`).
3. ✅ **"Voided by owner" appears even when a manager voided the payment.** The text is hard-coded at `routes/payments.js:44`. For an audit trail it should record who actually did it.
   - *Fixed:* the note is now, for example, "Voided by Ana Reyes (property manager)".
   - Older rows that say "Voided by owner" still show as Voided.
   - New tests cover the note in `payments.test.js` and `manager.test.js`.
4. ✅ **Managers see the heading "Property owner"** on Applications and Rent Payments (`OwnerApplications.jsx:27`, `OwnerPayments.jsx:28`). `PropertyList.jsx:16` already picks the right label by role, so the same approach would fix these.
   - *Fixed:* both pages say "Property manager" for managers, and the Applications intro says "the units you manage".
5. ✅ **The rent shown after a renewal is inconsistent.** I renewed a lease at ₱21,000. The tenancy page shows ₱21,000, but the owner's Rent Payments list still shows ₱20,000 for that tenant.
   - *Fixed:* the list now shows the lease's rent, falling back to the unit's listed rent, the same as the tenancy page.

## Doc and app don't match

- ✅ **Pay online with GCash (sandbox)** was advertised but unreachable. Commit `ab2a3ed` ("Use owner GCash payments…") removed the "Pay online" button from `TenantPayments.jsx`. The pages `/payments/:id/online` and `/payments/checkout/:code` still existed and worked end to end; I tested ₱2,000, which gave receipt RE-000002.
  - **Fixed:** the sandbox checkout is removed: its API routes, `src/gcash.js`, and the `OnlinePay` and `Checkout` pages.
  - Tenants pay the owner's own GCash, which is the flow from `ab2a3ed`. Receipts moved to `routes/receipts.js`.
  - The README now describes this flow.
  - The unused `gcash_checkouts` table is kept, so no live data is dropped.
- **Duplicate properties:** the README says "no duplicates at the same address", but the rule is the same name *and* the same address.
- **Tenant intro text:** it says "Rent is billed every month and due on the last day of the month" (`TenantPayments.jsx:23`), which is wrong for units billed every 2–12 months.

---

## Usability notes and suggested improvements

### Biggest wins
- **The GCash form invites double payment.** With ₱10,000 already awaiting the owner's confirmation, the "Pay with GCash" page still says "Amount due now ₱10,000" and prefills ₱10,000. Subtract pending submissions, or warn "You already have ₱10,000 waiting for confirmation."
- **Show billing frequency before people commit.** A unit billed "₱20,000/mo, every 2 months" means ₱40,000 bills, but the application cards and approval screens only say "₱20,000/mo". Show the per-bill amount and frequency to the tenant before applying and on the cards.
- **Status messages pile up.** An old "Please fix the errors below." stays on screen next to the next success message, and "Account created…" stays next to a later login error. Clear messages on the next submit or page change.
- **Mid-size screens overflow.** At about 860px wide the page is wider than the window (the dashboard hero and stat cards), and the Browse search box shrinks to a sliver. At phone width (about 500px) the layout is fine.
- **The live site sleeps.** Render's free plan shows "Service waking up" on the first visit, and it took about 20 seconds here. A paid instance or a keep-alive ping would avoid that, or at least warn users.

### Clearer wording
- A deactivated user sees "Invalid username/email or password." Consider "This account is deactivated. Contact your administrator."
- Some messages read like developer text: "Ensure this value is greater than or equal to 1." could become "Enter an amount of at least ₱1." A badly formatted number currently says "This field is required."
- The renewal message shows a raw date ("renewed until 2028-07-04"), while the rest of the app uses "Jul 4, 2028".
- Negative money shows as "₱-1,500"; the usual style is "-₱1,500".
- Password errors appear under *Confirm password* instead of *Password*.

### Smaller polish
- Record-payment prefill goes stale after a renewal: it stayed at ₱40,000 when the bill became ₱42,000.
- Admin editing their own account: the Active box is disabled but the Role dropdown isn't. Disable both. After a refused save, "You can't remove your own Admin role." also appears twice.
- The profile page doesn't preview the uploaded GCash QR, so owners can't check what tenants will scan.
- Notifications aren't marked as read when you open the page; you have to click "Mark all as read".
- Leftover "Phase · Accounts" label at the bottom of the sidebar on every page (`AppLayout.jsx:113`).
- After registering, people have to sign in again. Signing them in automatically would save a step.
- Confirmations use the browser's plain `confirm()` popups. An in-app dialog would match the design and could show more detail.
- The rent-to-own remaining balance appears only on the statement. It would be useful on the tenant's Rent & Payments page and the owner's tenancy page too.

---

## Not covered
- Actual file downloads (CSV), print dialogs, and copy-to-clipboard.
- Profile photo upload. The GCash QR and receipt screenshot uploads were tested.
- Rent reminders, sign-in lockout, sign-up rate limits and CSRF: by tests only.
- Supabase Row Level Security and Supabase image storage on the live site. Nothing was written to live.
- Screens narrower than about 500px, the browser's minimum window width.
