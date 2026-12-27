/**
 * Integration: the real service on a 127.0.0.1 node:http server (port 0,
 * chosen by the OS). Sync clients talk to it over HttpTransport, exactly as
 * they talk to an in-process FileService in the unit tests; simple
 * uploads, downloads, version listing, conflicts, sharing and every error
 * status are checked on the wire.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import net from 'node:net';
import { after, before, describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { randomBytes } from '../../src/errors.js';
import { buildApp } from '../../src/index.js';
import { MAX_UPLOAD_BYTES, createServer } from '../../src/service.js';
import { HttpTransport, SyncClient } from '../../src/sync.js';
import { START_MS } from '../../scripts/scenarios.js';

async function startServer() {
  const clock = new ManualClock(START_MS);
  const files = buildApp({ clock });
  const server = createServer(files);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const call = (user, method, path, { json, bytes, headers = {} } = {}) => fetch(`${base}${path}`, {
    method,
    headers: {
      ...(user ? { 'x-user-id': user } : {}),
      ...(json !== undefined ? { 'content-type': 'application/json' } : {}),
      ...(bytes !== undefined ? { 'content-type': 'application/octet-stream' } : {}),
      ...headers,
    },
    body: json !== undefined ? (typeof json === 'string' ? json : JSON.stringify(json)) : bytes,
  });
  const device = (user) => new SyncClient({ transport: new HttpTransport(base, user) });
  return { files, clock, base, call, device, close: () => new Promise((resolve) => server.close(resolve)) };
}

describe('file storage over HTTP', () => {
  let s;
  before(async () => {
    s = await startServer();
  });
  after(() => s.close());

  it('syncs a file between two devices, moving only changed blocks', async () => {
    const laptop = s.device('ana');
    const phone = s.device('ana');
    const data = randomBytes(300_000, 1);
    const { file, stats } = await laptop.upload('photo.raw', data);
    assert.equal(stats.uploadedBytes, 300_000);
    assert.ok((await phone.pull(file.id)).data.equals(data));

    const edited = Buffer.concat([Buffer.from('header v2'), data]);
    const saved = await laptop.save(file.id, edited);
    assert.equal(saved.status, 'saved');
    assert.equal(saved.stats.uploadedBlocks, 1);
    const pulled = await phone.pull(file.id);
    assert.ok(pulled.data.equals(edited));
    assert.equal(pulled.stats.downloadedBlocks, 1);

    const res = await s.call('ana', 'GET', `/files/${file.id}/versions`);
    assert.equal(res.status, 200);
    assert.deepEqual((await res.json()).versions.map((v) => [v.version, v.size, v.basedOn]), [[1, 300_000, 0], [2, 300_009, 1]]);
  });

  it('accepts a simple upload, downloads any version, and answers 304 for an unchanged ETag', async () => {
    const res = await s.call('ana', 'POST', '/files/upload?name=notes.txt', { bytes: Buffer.from('first draft') });
    assert.equal(res.status, 201);
    const file = await res.json();
    assert.equal(res.headers.get('location'), `/files/${file.id}`);

    const put = await s.call('ana', 'PUT', `/files/${file.id}/content?baseVersion=1`, { bytes: Buffer.from('second draft') });
    assert.equal(put.status, 201);
    assert.equal((await put.json()).file.version, 2);

    const v1 = await s.call('ana', 'GET', `/files/${file.id}/content?version=1`);
    assert.equal(await v1.text(), 'first draft');
    const latest = await s.call('ana', 'GET', `/files/${file.id}/content`);
    assert.equal(await latest.text(), 'second draft');
    assert.equal(latest.headers.get('x-file-version'), '2');
    const etag = latest.headers.get('etag');
    const again = await s.call('ana', 'GET', `/files/${file.id}/content`, { headers: { 'if-none-match': etag } });
    assert.equal(again.status, 304);

    const same = await s.call('ana', 'PUT', `/files/${file.id}/content?baseVersion=2`, { bytes: Buffer.from('second draft') });
    assert.equal(same.status, 200);
    assert.equal((await same.json()).status, 'unchanged');
  });

  it('turns a stale save into 409 with a conflicted copy, over the sync protocol', async () => {
    const ana = s.device('ana');
    const bob = s.device('bob');
    const { file } = await ana.upload('budget.csv', Buffer.from('item,cost\n'.repeat(300)));
    const share = await s.call('ana', 'PUT', `/files/${file.id}/shares/bob`, { json: { role: 'editor' } });
    assert.equal(share.status, 200);
    await bob.pull(file.id);
    await bob.save(file.id, Buffer.from('item,cost,owner\n'.repeat(300)));
    s.clock.advance(60_000);
    const r = await ana.save(file.id, Buffer.from('item,cost,due\n'.repeat(300)));
    assert.equal(r.status, 'conflict');
    assert.equal(r.conflictedCopy.name, "budget (ana's conflicted copy 2026-03-02).csv");
    const list = await (await s.call('bob', 'GET', '/files')).json();
    assert.ok(list.files.some((f) => f.id === r.conflictedCopy.id && f.conflictOf === file.id));
    const head = await (await s.call('ana', 'GET', `/files/${file.id}/content`)).text();
    assert.ok(head.startsWith('item,cost,owner'));
  });

  it('enforces sharing on every route', async () => {
    const res = await s.call('ana', 'POST', '/files/upload?name=secret.txt', { bytes: Buffer.from('top secret') });
    const file = await res.json();
    assert.equal((await s.call('eve', 'GET', `/files/${file.id}`)).status, 404);
    assert.equal((await s.call('eve', 'GET', `/files/${file.id}/content`)).status, 404);
    assert.equal((await s.call('eve', 'GET', `/blocks/${file.blocks[0]}`)).status, 404);
    await s.call('ana', 'PUT', `/files/${file.id}/shares/cara`, { json: { role: 'viewer' } });
    assert.equal(await (await s.call('cara', 'GET', `/files/${file.id}/content`)).text(), 'top secret');
    assert.equal((await s.call('cara', 'GET', `/blocks/${file.blocks[0]}`)).status, 200);
    const write = await s.call('cara', 'PUT', `/files/${file.id}/content?baseVersion=1`, { bytes: Buffer.from('defaced') });
    assert.equal(write.status, 403);
    assert.equal((await s.call('cara', 'PUT', `/files/${file.id}/shares/eve`, { json: { role: 'viewer' } })).status, 403);
    const shares = await (await s.call('cara', 'GET', `/files/${file.id}/shares`)).json();
    assert.deepEqual(shares.access, [{ user: 'ana', role: 'owner' }, { user: 'cara', role: 'viewer' }]);
    assert.equal((await s.call('ana', 'DELETE', `/files/${file.id}/shares/cara`)).status, 200);
    assert.equal((await s.call('cara', 'GET', `/files/${file.id}`)).status, 404);
  });

  it('de-duplicates blocks uploaded concurrently by many clients', async () => {
    const block = randomBytes(5000, 7);
    const hash = sha256(block);
    const before = s.files.blocks.stats();
    const results = await Promise.all(Array.from({ length: 20 }, (_, i) => s.call(`user${i}`, 'PUT', `/blocks/${hash}`, { bytes: block })));
    // Each user is told "new to you"; that nineteen of them were duplicates stays inside.
    assert.deepEqual(results.map((r) => r.status), Array(20).fill(201));
    const after = s.files.blocks.stats();
    assert.equal(after.blocks - before.blocks, 1);
    assert.equal(after.duplicatePuts - before.duplicatePuts, 19);
  });

  it('answers missing-block queries per user', async () => {
    const block = randomBytes(1000, 8);
    const hash = sha256(block);
    await s.call('dan', 'PUT', `/blocks/${hash}`, { bytes: block });
    const mine = await (await s.call('dan', 'POST', '/blocks/missing', { json: { hashes: [hash] } })).json();
    const theirs = await (await s.call('fay', 'POST', '/blocks/missing', { json: { hashes: [hash] } })).json();
    assert.deepEqual([mine.missing, theirs.missing], [[], [hash]]);
  });

  it('returns the right error status for bad requests', async () => {
    const file = await (await s.call('ana', 'POST', '/files/upload?name=e.txt', { bytes: Buffer.from('x') })).json();
    const cases = [
      [401, null, 'GET', '/files', {}],
      [401, 'bad user!', 'GET', '/files', {}],
      [404, 'ana', 'GET', '/nope', {}],
      [404, 'ana', 'GET', '/files/f999', {}],
      [404, 'ana', 'GET', `/files/${file.id}?version=9`, {}],
      [400, 'ana', 'GET', `/files/${file.id}?version=0`, {}],
      [400, 'ana', 'GET', `/files/${file.id}?version=1abc`, {}],
      [405, 'ana', 'DELETE', `/files/${file.id}`, {}],
      [405, 'ana', 'GET', '/blocks/missing', {}],
      [415, 'ana', 'POST', '/files', { bytes: Buffer.from('{}') }],
      [415, 'ana', 'PUT', `/blocks/${'0'.repeat(64)}`, { json: {} }],
      [400, 'ana', 'POST', '/files', { json: 'not json' }],
      [400, 'ana', 'POST', '/files', { json: [] }],
      [400, 'ana', 'POST', '/files', { json: { name: 'x', blocks: ['abc'], size: 3 } }],
      [400, 'ana', 'PUT', `/blocks/${'0'.repeat(64)}`, { bytes: Buffer.from('does not match') }],
      [400, 'ana', 'PUT', '/blocks/NOTAHASH', { bytes: Buffer.from('x') }],
      [400, 'ana', 'POST', '/files/upload', { bytes: Buffer.from('no name') }],
      [400, 'ana', 'PUT', `/files/${file.id}/content`, { bytes: Buffer.from('no base') }],
      [400, 'ana', 'PUT', `/files/${file.id}/shares/bob`, { json: { role: 'admin' } }],
      [400, 'ana', 'GET', '/files/%E0%A4%A', {}],
      [413, 'ana', 'POST', '/files/upload?name=big', { bytes: Buffer.alloc(MAX_UPLOAD_BYTES + 1) }],
    ];
    for (const [expected, user, method, path, body] of cases) {
      const res = await s.call(user, method, path, body);
      assert.equal(res.status, expected, `${method} ${path}`);
      if (res.status !== 304) assert.equal(typeof (await res.json()).error, 'string');
    }
  });

  it('reports health without identity', async () => {
    const res = await s.call(null, 'GET', '/health');
    assert.equal(res.status, 200);
    assert.equal((await res.json()).status, 'ok');
  });

  it('answers 400 to a request target that is not a URL', async () => {
    // fetch cleans up odd targets, so this writes the request line itself.
    const { hostname, port } = new URL(s.base);
    const answer = await new Promise((resolve, reject) => {
      const socket = net.connect(port, hostname, () => socket.write('GET // HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n'));
      let text = '';
      socket.on('data', (d) => { text += d; });
      socket.on('error', reject);
      socket.on('close', () => resolve(text));
    });
    assert.match(answer, /^HTTP\/1\.1 400 /);
    assert.match(answer, /bad request target/);
  });
});
