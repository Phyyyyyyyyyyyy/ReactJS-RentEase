import assert from 'node:assert/strict';
import { afterEach, describe, it } from 'node:test';
import { AssistantError } from '../src/assistant.js';
import { makeApplication, makeProperty, makeUnit, makeUser, setup } from './helpers.js';

let env;
afterEach(() => env?.close());

/** A stand-in for Gemini that records what it was sent. */
function fakeAssistant() {
  const calls = [];
  const ask = async (input) => {
    calls.push(input);
    return 'Open Browse Properties.';
  };
  return { ask, calls };
}

describe('help assistant', () => {
  it('needs a signed-in user', async () => {
    env = await setup({ assistant: fakeAssistant().ask });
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
    env = await setup({ assistant: fake.ask });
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
    env = await setup({ assistant: fake.ask });
    const owner = await makeUser(env.db, 'owner', 'owner');
    await makeProperty(env.db, owner, { name: 'Lahug' });
    await env.client.login(owner);
    await env.client.post('/assistant/', { messages: [{ role: 'user', content: 'Where is my income?' }] });
    assert.match(fake.calls[0].system, /role is Property Owner/);
    assert.match(fake.calls[0].system, /Finances:/);
    assert.match(fake.calls[0].system, /Properties: 1/);
  });

  it('checks the messages', async () => {
    env = await setup({ assistant: fakeAssistant().ask });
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
    env = await setup({ assistant: fake.ask });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const history = Array.from({ length: 13 }, (_, i) => ({ role: i % 2 ? 'assistant' : 'user', content: `m${i}` }));
    assert.equal((await env.client.post('/assistant/', { messages: history })).status, 200);
    const sent = fake.calls[0].messages;
    assert.equal(sent[0].role, 'user');
    assert.equal(sent.at(-1).content, 'm12');
    assert.ok(sent.length <= 10);
  });

  it('limits how many questions a user can ask', async () => {
    env = await setup({ assistant: fakeAssistant().ask, assistantLimit: { limit: 2, windowMs: 60_000 } });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const ask = () => env.client.post('/assistant/', { messages: [{ role: 'user', content: 'hi' }] });
    assert.equal((await ask()).status, 200);
    assert.equal((await ask()).status, 200);
    assert.equal((await ask()).status, 429);
  });

  it('shows a friendly message when the free limit is used up', async () => {
    env = await setup({ assistant: async () => { throw new AssistantError('The assistant has reached its free daily limit.', 429); } });
    await env.client.login(await makeUser(env.db, 'tenant', 'tenant'));
    const res = await env.client.post('/assistant/', { messages: [{ role: 'user', content: 'hi' }] });
    assert.equal(res.status, 429);
    assert.match(res.json.message, /free daily limit/);
  });
});
