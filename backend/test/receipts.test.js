import assert from 'node:assert/strict';
import { afterEach, beforeEach, describe, it } from 'node:test';
import { monthStart } from '../src/billing.js';
import { addDays, nowIso, today } from '../src/lib/format.js';
import { makeApplication, makeProperty, makeUnit, makeUser, setup } from './helpers.js';

let env;
let db;
let client;
let owner;
let tenant;
let tenancy;

beforeEach(async () => {
  env = await setup();
  ({ db, client } = env);
  owner = await makeUser(db, 'owner', 'owner');
  tenant = await makeUser(db, 'tenant', 'tenant');
  const prop = await makeProperty(db, owner, { name: 'Lahug', address: 'A' });
  const unit = await makeUnit(db, prop, { name: '101', rent: 8000, status: 'occupied' });
  const start = monthStart(addDays(monthStart(today()), -1)); // last month: two bills
  tenancy = await makeApplication(db, tenant, unit, { status: 'approved', approved_at: `${start}T02:00:00.000Z` });
  await client.login(tenant);
});
afterEach(() => env.close());

/** A ₱8,000 GCash payment with the given status. */
const pay = (status) => db.insert(
  `INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, status, recorded_by_id, reviewed_at, created_at)
   VALUES (?, 800000, 'gcash', '1234567890123', ?, ?, ?, ?, ?)`,
  [tenancy.id, today(), status, tenant.id, status === 'confirmed' ? nowIso() : null, nowIso()]);

describe('receipts', () => {
  it('shows a receipt for a confirmed payment to the tenant and the owner only', async () => {
    const id = await pay('confirmed');
    const { json } = await client.get(`/payments/${id}/receipt/`);
    assert.equal(json.receipt.number, `RE-${String(id).padStart(6, '0')}`);
    assert.deepEqual([json.receipt.amount, json.receipt.method_display, json.receipt.unit, json.receipt.balance_now],
      ['8000.00', 'GCash', '101', '8000.00']);
    await client.login(owner);
    assert.equal((await client.get(`/payments/${id}/receipt/`)).status, 200);
    await client.login(await makeUser(db, 'snoop', 'tenant'));
    assert.equal((await client.get(`/payments/${id}/receipt/`)).status, 404);
    await client.login(await makeUser(db, 'owner2', 'owner'));
    assert.equal((await client.get(`/payments/${id}/receipt/`)).status, 404);
  });

  it('has no receipt until a payment is confirmed', async () => {
    const id = await pay('pending');
    assert.equal((await client.get(`/payments/${id}/receipt/`)).status, 404);
  });
});

describe('no online checkout', () => {
  // Tenants pay the owner's own GCash and the owner confirms it. The old sandbox
  // checkout confirmed payments with no money moving, so it must stay gone.
  it("can't start or pay a checkout", async () => {
    assert.equal((await client.post(`/payments/${tenancy.id}/checkout/`, { amount: '8000' })).status, 404);
    assert.equal((await client.get('/payments/checkout/abcdefghijklmnop/')).status, 404);
    assert.equal((await client.post('/payments/checkout/abcdefghijklmnop/pay/')).status, 404);
    assert.equal((await db.get('SELECT COUNT(*) AS n FROM payments')).n, 0);
  });
});
