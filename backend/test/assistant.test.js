import assert from 'node:assert/strict';
import { afterEach, describe, it } from 'node:test';
import ExcelJS from 'exceljs';
import { AssistantError } from '../src/assistant.js';
import { makeApplication, makeProperty, makeUnit, makeUser, setup } from './helpers.js';

let env;
afterEach(() => env?.close());

/** A stand-in for Gemini that records what it was sent. `answer` is what extract() returns. */
function fakeAssistant(answer = {}) {
  const calls = [];
  const extracts = [];
  return {
    calls,
    extracts,
    ask: async (input) => {
      calls.push(input);
      return 'Open Browse Properties.';
    },
    extract: async (input) => {
      extracts.push(input);
      return answer;
    },
  };
}

describe('help assistant', () => {
  it('needs a signed-in user', async () => {
    env = await setup({ assistant: fakeAssistant() });
    assert.equal((await env.client.post('/assistant/', { messages: [{ role: 'user', content: 'hi' }] })).status, 401);
  });

  it('reports when it is not set up', async () => {
    env = await setup({ assistant: null });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    assert.deepEqual((await env.client.get('/assistant/')).json, { enabled: false });
    const res = await env.client.post('/assistant/', { messages: [{ role: 'user', content: 'hi' }] });
    assert.equal(res.status, 503);
  });

  it('answers with a prompt for the role from the session, not the request', async () => {
    const fake = fakeAssistant();
    env = await setup({ assistant: fake });
    const owner = await makeUser(env.db, 'owner', 'owner');
    const tenant = await makeUser(env.db, 'tenant', 'tenant');
    const unit = await makeUnit(env.db, await makeProperty(env.db, owner, { name: 'Lahug' }), { name: '101', rent: 8000 });
    await makeApplication(env.db, tenant, unit);
    await env.client.login(tenant);

    assert.deepEqual((await env.client.get('/assistant/')).json, { enabled: true });
    const res = await env.client.post('/assistant/', {
      role: 'owner', // ignored
      messages: [{ role: 'user', content: 'How do I pay rent?' }],
    });
    assert.equal(res.status, 200);
    assert.equal(res.json.reply, 'Open Browse Properties.');

    const { system, messages } = fake.calls[0];
    assert.match(system, /role is Tenant/);
    assert.match(system, /Rent & Payments/);
    assert.doesNotMatch(system, /Finances:/);
    assert.match(system, /Pending applications: 1/);
    assert.deepEqual(messages, [{ role: 'user', content: 'How do I pay rent?' }]);
  });

  it('gives owners their own guide and counts', async () => {
    const fake = fakeAssistant();
    env = await setup({ assistant: fake });
    const owner = await makeUser(env.db, 'owner', 'owner');
    await makeProperty(env.db, owner, { name: 'Lahug' });
    await env.client.login(owner);
    await env.client.post('/assistant/', { messages: [{ role: 'user', content: 'Where is my income?' }] });
    assert.match(fake.calls[0].system, /role is Property Owner/);
    assert.match(fake.calls[0].system, /Finances:/);
    assert.match(fake.calls[0].system, /Properties: 1/);
  });

  it('checks the messages', async () => {
    env = await setup({ assistant: fakeAssistant() });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const send = (messages) => env.client.post('/assistant/', { messages });
    assert.equal((await send([])).status, 400);
    assert.equal((await send('hi')).status, 400);
    assert.equal((await send([{ role: 'user', content: '   ' }])).status, 400);
    assert.equal((await send([{ role: 'user', content: 'x'.repeat(1001) }])).status, 400);
    assert.equal((await send([{ role: 'assistant', content: 'Hello' }])).status, 400);
  });

  it('keeps only the latest turns and drops a leading assistant message', async () => {
    const fake = fakeAssistant();
    env = await setup({ assistant: fake });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const history = Array.from({ length: 13 }, (_, i) => ({ role: i % 2 ? 'assistant' : 'user', content: `m${i}` }));
    assert.equal((await env.client.post('/assistant/', { messages: history })).status, 200);
    const sent = fake.calls[0].messages;
    assert.equal(sent[0].role, 'user');
    assert.equal(sent.at(-1).content, 'm12');
    assert.ok(sent.length <= 10);
  });

  it('limits how many questions a user can ask', async () => {
    env = await setup({ assistant: fakeAssistant(), aiLimits: { chat: { limit: 2, windowMs: 60_000 }, files: { limit: 2, windowMs: 60_000 } } });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const ask = () => env.client.post('/assistant/', { messages: [{ role: 'user', content: 'hi' }] });
    assert.equal((await ask()).status, 200);
    assert.equal((await ask()).status, 200);
    assert.equal((await ask()).status, 429);
  });

  it('shows a friendly message when the free limit is used up', async () => {
    env = await setup({ assistant: { ask: async () => { throw new AssistantError('The assistant has reached its free daily limit.', 429); } } });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const res = await env.client.post('/assistant/', { messages: [{ role: 'user', content: 'hi' }] });
    assert.equal(res.status, 429);
    assert.match(res.json.message, /free daily limit/);
  });
});

const PNG = Buffer.from('89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489', 'hex');
const png = (name = 'file.png') => new File([PNG], name, { type: 'image/png' });

describe('reading a listing file (owner)', () => {
  const AI_DRAFT = {
    property: {
      name: '  Lahug   Residences ', property_type: 'mansion', address: 'Salinas Dr', city: 'Cebu City',
      description: 'Near IT Park.', amenities: 'Wi-Fi, Parking',
    },
    units: [
      { name: 'Room 1', bedrooms: 1, bathrooms: 1, floor_area: 18, monthly_rent: 8500 },
      { name: 'Room 1', bedrooms: -2, bathrooms: 1, floor_area: 18.6, monthly_rent: 0 },
    ],
  };

  it('turns the file into a cleaned draft without saving anything', async () => {
    const fake = fakeAssistant(AI_DRAFT);
    env = await setup({ assistant: fake });
    await env.client.login(await makeUser(env.db, 'owner', 'owner'));
    const res = await env.client.postForm('/assistant/property-draft/', { file: png('flyer.png') });
    assert.equal(res.status, 200);
    const { property, units } = res.json.draft;
    assert.equal(property.name, 'Lahug Residences');
    assert.equal(property.property_type, ''); // not one of the real types
    assert.equal(property.city, 'Cebu City');
    assert.deepEqual(units[0], { name: 'Room 1', bedrooms: '1', bathrooms: '1', floor_area: '18', monthly_rent: '8500' });
    assert.equal(units[1].name, 'Room 1 (2)'); // duplicate names made unique
    assert.equal(units[1].bedrooms, '0');
    assert.equal(units[1].monthly_rent, ''); // no rent guessed
    assert.equal(fake.extracts[0].file.mimeType, 'image/png');
    assert.equal((await env.db.get('SELECT COUNT(*) AS n FROM properties')).n, 0);
  });

  it('reads PDFs and text files, and refuses other files', async () => {
    const fake = fakeAssistant(AI_DRAFT);
    env = await setup({ assistant: fake });
    await env.client.login(await makeUser(env.db, 'owner', 'owner'));
    const send = (file) => env.client.postForm('/assistant/property-draft/', { file });
    assert.equal((await send(new File(['%PDF-1.7 fake'], 'listing.pdf'))).status, 200);
    assert.equal(fake.extracts[0].file.mimeType, 'application/pdf');
    assert.equal((await send(new File(['Lahug Residences, Cebu City. Room 1 P8,500'], 'notes.txt'))).status, 200);
    assert.match(fake.extracts[1].file.text, /Lahug Residences/);
    for (const file of [new File(['<script>x</script>'], 'x.html'), new File(['MZ'], 'x.exe'), new File(['hello'], 'x.png')]) {
      const res = await send(file);
      assert.equal(res.status, 400, file.name);
      assert.ok(res.json.errors.file);
    }
    assert.equal((await env.client.postForm('/assistant/property-draft/', {})).status, 400);
    assert.equal(fake.extracts.length, 2);
  });

  it('is for owners only', async () => {
    env = await setup({ assistant: fakeAssistant(AI_DRAFT) });
    for (const role of ['tenant', 'manager', 'admin']) {
      await env.client.login(await makeUser(env.db, role, role));
      assert.equal((await env.client.postForm('/assistant/property-draft/', { file: png() })).status, 403, role);
    }
  });

  it('limits how many files a user can read', async () => {
    env = await setup({
      assistant: fakeAssistant(AI_DRAFT),
      aiLimits: { chat: { limit: 5, windowMs: 60_000 }, files: { limit: 1, windowMs: 60_000 } },
    });
    await env.client.login(await makeUser(env.db, 'owner', 'owner'));
    assert.equal((await env.client.postForm('/assistant/property-draft/', { file: png() })).status, 200);
    assert.equal((await env.client.postForm('/assistant/property-draft/', { file: png() })).status, 429);
  });
});

describe('reading a GCash receipt (tenant)', () => {
  let owner;
  let tenant;
  let tenancy;
  const receipt = (extra = {}) => ({
    is_gcash_receipt: true, amount: 8500, reference_number: '1234 567 890123', date: '2026-11-05',
    recipient_name: 'MA****A S.', recipient_number: '+63 917 *** 4567', ...extra,
  });
  const begin = async (answer) => {
    env = await setup({ assistant: fakeAssistant(answer) });
    owner = await makeUser(env.db, 'owner', 'owner', { gcash_number: '09171234567', gcash_name: 'Maria Santos' });
    tenant = await makeUser(env.db, 'tenant', 'tenant');
    const prop = await makeProperty(env.db, owner, { name: 'Lahug' });
    const unit = await makeUnit(env.db, prop, { name: '101', rent: 8500, status: 'occupied' });
    tenancy = await makeApplication(env.db, tenant, unit, { status: 'approved', approved_at: '2026-10-01T02:00:00.000Z' });
    await env.client.login(tenant);
  };
  const read = (id = tenancy.id, file = png('receipt.png')) => env.client.postForm(`/assistant/gcash-receipt/${id}/`, { proof: file });

  it('fills in the amount, reference number and date', async () => {
    await begin(receipt());
    const res = await read();
    assert.equal(res.status, 200);
    assert.deepEqual(res.json.fields, { amount: '8500', reference_number: '1234567890123', paid_on: '2026-11-05' });
    assert.deepEqual(res.json.warnings, []);
  });

  it('warns about another recipient and unreadable fields', async () => {
    await begin(receipt({ recipient_number: '0918 *** 9999', reference_number: '12345', date: '2999-01-01', amount: 0 }));
    const res = await read();
    assert.deepEqual(res.json.fields, { amount: '', reference_number: '', paid_on: '' });
    assert.equal(res.json.warnings.length, 4);
    assert.match(res.json.warnings.join(' '), /ending 9999/);
  });

  it('warns when the reference number was already submitted', async () => {
    await begin(receipt());
    await env.db.insert(
      `INSERT INTO payments (tenancy_id, amount, method, reference_number, paid_on, status, recorded_by_id, created_at)
       VALUES (?, 850000, 'gcash', '1234567890123', '2026-11-05', 'pending', ?, '2026-11-05T00:00:00Z')`,
      [tenancy.id, tenant.id],
    );
    assert.match((await read()).json.warnings.join(' '), /already been submitted/);
  });

  it('says so when the image is not a GCash receipt', async () => {
    await begin({ is_gcash_receipt: false });
    const res = await read();
    assert.deepEqual(res.json.fields, {});
    assert.match(res.json.warnings[0], /doesn't look like a GCash receipt/);
  });

  it("only reads images, and only for the tenant's own tenancy", async () => {
    await begin(receipt());
    assert.equal((await read(tenancy.id, new File(['%PDF-1.7'], 'r.pdf'))).status, 400);
    assert.equal((await read(99999)).status, 404);
    await env.client.login(await makeUser(env.db, 'other', 'tenant'));
    assert.equal((await read()).status, 404);
    await env.client.login(owner);
    assert.equal((await read()).status, 403);
  });
});

describe('reading an Excel listing (owner)', () => {
  const xlsx = async (rows, name = 'units.xlsx') => {
    const workbook = new ExcelJS.Workbook();
    const sheet = workbook.addWorksheet('Units');
    rows.forEach((row) => sheet.addRow(row));
    return new File([await workbook.xlsx.writeBuffer()], name);
  };

  it('sends the spreadsheet to the AI as text, one row per line', async () => {
    const fake = fakeAssistant({ property: { name: 'Mabolo Lofts' }, units: [] });
    env = await setup({ assistant: fake });
    await env.client.login(await makeUser(env.db, 'owner', 'owner'));
    const file = await xlsx([
      ['Mabolo Lofts, 12 Juan Luna Ave, Mabolo, Cebu City'],
      ['Unit', 'Bedrooms', 'Baths', 'Sqm', 'Rent'],
      ['L1', 1, 1, 30, 12000],
      ['L2', 2, 1, 42, 15500],
    ]);
    const res = await env.client.postForm('/assistant/property-draft/', { file });
    assert.equal(res.status, 200);
    const { text } = fake.extracts[0].file;
    assert.match(text, /^Sheet: Units/);
    assert.match(text, /Unit\tBedrooms\tBaths\tSqm\tRent/);
    assert.match(text, /L2\t2\t1\t42\t15500/);
  });

  it('explains old .xls files, and refuses fake or broken spreadsheets', async () => {
    const fake = fakeAssistant({});
    env = await setup({ assistant: fake });
    await env.client.login(await makeUser(env.db, 'owner', 'owner'));
    const send = (file) => env.client.postForm('/assistant/property-draft/', { file });
    const oldExcel = Buffer.concat([Buffer.from('d0cf11e0a1b11ae1', 'hex'), Buffer.alloc(64)]);
    let res = await send(new File([oldExcel], 'units.xls'));
    assert.equal(res.status, 400);
    assert.match(res.json.errors.file[0], /Save As/);
    res = await send(new File(['not a spreadsheet'], 'units.xlsx'));
    assert.equal(res.status, 400);
    res = await send(new File([Buffer.from('504b0304', 'hex'), 'broken zip'], 'units.xlsx'));
    assert.equal(res.status, 400);
    assert.match(res.json.errors.file[0], /Couldn't read that spreadsheet/);
    res = await send(await xlsx([]));
    assert.equal(res.status, 400);
    assert.equal(fake.extracts.length, 0);
  });
});
