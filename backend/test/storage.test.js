/**
 * Images kept in Supabase Storage (used on Render, whose own disk is wiped on restart).
 * The Supabase client talks to an in-memory fake of the Storage API here.
 */
import assert from 'node:assert/strict';
import { afterEach, beforeEach, describe, it } from 'node:test';
import { supabaseStorage } from '../src/lib/storage.js';
import { makeUser, reload, setup } from './helpers.js';

const PNG = Buffer.from('89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489', 'hex');
const json = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });

/** Just enough of the Supabase Storage API: buckets, upload, download, delete. */
function fakeSupabase() {
  const buckets = new Map();
  const objects = new Map(); // "bucket/path" -> { body, type }
  const calls = [];
  const fetch = async (url, init = {}) => {
    const method = init.method || 'GET';
    const route = new URL(url).pathname.replace('/storage/v1', '');
    calls.push(`${method} ${route}`);
    let m;
    if (method === 'GET' && (m = route.match(/^\/bucket\/([^/]+)$/))) {
      return buckets.has(m[1]) ? json(buckets.get(m[1])) : json({ statusCode: '404', error: 'not_found', message: 'Bucket not found' }, 400);
    }
    if (method === 'POST' && route === '/bucket') {
      const body = JSON.parse(init.body);
      buckets.set(body.name || body.id, { name: body.name || body.id, public: body.public });
      return json({ name: body.name || body.id });
    }
    if (method === 'POST' && (m = route.match(/^\/object\/(.+)$/))) {
      const body = Buffer.from(init.body instanceof Uint8Array ? init.body : await new Response(init.body).arrayBuffer());
      objects.set(decodeURIComponent(m[1]), { body, type: new Headers(init.headers).get('content-type') });
      return json({ Key: m[1] });
    }
    if (method === 'GET' && (m = route.match(/^\/object\/(.+)$/))) {
      const object = objects.get(decodeURIComponent(m[1]));
      return object ? new Response(object.body, { headers: { 'content-type': object.type } })
        : json({ statusCode: '404', error: 'not_found', message: 'Object not found' }, 400);
    }
    if (method === 'DELETE' && (m = route.match(/^\/object\/([^/]+)$/))) {
      for (const prefix of JSON.parse(init.body).prefixes) objects.delete(`${m[1]}/${prefix}`);
      return json([]);
    }
    return json({ message: `unexpected ${method} ${route}` }, 500);
  };
  return { fetch, buckets, objects, calls };
}

let env;
let fake;
let user;
beforeEach(async () => {
  fake = fakeSupabase();
  env = await setup({ media: supabaseStorage({ url: 'http://supabase.test', key: 'secret', bucket: 'media', fetch: fake.fetch }) });
  user = await makeUser(env.db, 'alice', 'owner');
  await env.client.login(user);
});
afterEach(() => env.close());

const base = { first_name: 'A', last_name: 'B', email: 'alice@example.com' };
const upload = (fields) => env.client.postForm('/profile/', { ...base, ...fields });

describe('images in Supabase Storage', () => {
  it('uploads to a private bucket and serves the image back', async () => {
    const response = await upload({ gcash_qr: new File([PNG], 'qr.png'), gcash_number: '09171234567', gcash_name: 'Alice B' });
    assert.equal(response.status, 200);
    const url = response.json.user.gcash_qr;
    assert.match(url, /^\/media\/gcash_qr\/qr_[0-9a-f]+\.png$/);

    assert.deepEqual([...fake.buckets.values()], [{ name: 'media', public: false }]);
    assert.ok(fake.objects.has(`media/${url.replace('/media/', '')}`));
    assert.equal(fake.objects.get(`media/${url.replace('/media/', '')}`).type, 'image/png');

    const image = await fetch(`${env.client.base}${url}`);
    assert.equal(image.status, 200);
    assert.equal(image.headers.get('content-type'), 'image/png');
    assert.deepEqual(Buffer.from(await image.arrayBuffer()), PNG);
    // Nothing was written to the local folder.
    assert.equal((await reload(env.db, 'users', user)).gcash_qr, url.replace('/media/', ''));
  });

  it('creates the bucket only once', async () => {
    await upload({ profile_photo: new File([PNG], 'a.png') });
    await upload({ profile_photo: new File([PNG], 'b.png') });
    assert.equal(fake.calls.filter((c) => c === 'POST /bucket').length, 1);
  });

  it('deletes the old image when it is replaced or cleared', async () => {
    const first = (await upload({ profile_photo: new File([PNG], 'one.png') })).json.user.photo;
    const second = (await upload({ profile_photo: new File([PNG], 'two.png') })).json.user.photo;
    assert.ok(!fake.objects.has(`media/${first.replace('/media/', '')}`));
    assert.ok(fake.objects.has(`media/${second.replace('/media/', '')}`));
    await upload({ 'profile_photo-clear': 'on' });
    assert.equal(fake.objects.size, 0);
  });

  it('answers 404 for missing images and paths it never creates', async () => {
    for (const path of ['/media/gcash_qr/missing_00.png', '/media/gcash_qr/x.html', '/media/gcash_qr%2F..%2F..%2Fsecret.png']) {
      const response = await fetch(`${env.client.base}${path}`);
      assert.equal(response.status, 404, path);
    }
    assert.ok(!fake.calls.some((c) => c.includes('.env') || c.includes('.html') || c.includes('..')));
  });
});
