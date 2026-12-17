/**
 * Integration: the Drive API on a real node:http server (127.0.0.1, port
 * 0). Resumable uploads with a connection cut half-way through a part,
 * idempotent commits, 409 conflicted copies, long-poll notifications,
 * links, the status codes, request ids, structured logs and GET /metrics.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import http from 'node:http';
import { after, before, describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { DriveClient, HttpDriveTransport } from '../../src/drive-client.js';
import { counterIds, mulberry32, randomBytes } from '../../src/errors.js';
import { buildDrive } from '../../src/index.js';
import { createLogger } from '../../src/log.js';
import { ROOT } from '../../src/namespace.js';
import { createServer } from '../../src/service.js';
import { START_MS } from '../../scripts/scenarios.js';

let server;
let base;
let drive;
const logLines = [];

const call = async (user, method, path, { json, bytes, headers = {} } = {}) => {
  const res = await fetch(`${base}${path}`, {
    method,
    headers: {
      ...(user ? { 'x-user-id': user } : {}),
      ...(json !== undefined ? { 'content-type': 'application/json' } : {}),
      ...(bytes !== undefined ? { 'content-type': 'application/octet-stream' } : {}),
      ...headers,
    },
    body: json !== undefined ? JSON.stringify(json) : bytes,
  });
  const type = res.headers.get('content-type') ?? '';
  const body = type.includes('json') ? await res.json() : Buffer.from(await res.arrayBuffer());
  return { status: res.status, body, headers: res.headers };
};

/** Sends half of a part and closes the socket: a real dropped connection. */
const dropMidBody = (path, user, bytes) => new Promise((resolve) => {
  const req = http.request(`${base}${path}`, { method: 'PUT', headers: { 'x-user-id': user, 'content-type': 'application/octet-stream', 'content-length': bytes.length } });
  req.on('error', () => resolve());
  req.on('response', (res) => {
    res.resume();
    resolve();
  });
  req.write(bytes.subarray(0, bytes.length >> 1), () => setTimeout(() => {
    req.destroy();
    resolve();
  }, 20));
});

const waitFor = async (check) => {
  for (let i = 0; i < 200 && !check(); i++) await new Promise((r) => setTimeout(r, 5));
  assert.ok(check(), 'condition not reached');
};

const blocksOf = (parts) => parts.map((p) => ({ hash: sha256(p), size: p.length }));
const split4k = (data) => Array.from({ length: Math.ceil(data.length / 4096) }, (_, i) => data.subarray(i * 4096, (i + 1) * 4096));

before(async () => {
  const logger = createLogger({ sink: (l) => logLines.push(JSON.parse(l)), clock: new ManualClock(START_MS) });
  const built = buildDrive({ clock: new ManualClock(START_MS), logger, linkTokens: counterIds('link') });
  drive = built.drive;
  server = createServer(built.files, { drive, metrics: built.metrics, logger });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(async () => {
  server.closeAllConnections?.();
  await new Promise((resolve) => server.close(resolve));
});

describe('Drive over HTTP', () => {
  it('a resumable upload survives a connection cut half-way through a part', async () => {
    const data = randomBytes(16_384, 1);
    const parts = split4k(data);
    const start = await call('ana', 'POST', '/drive/uploads', { json: { ns: 'u.ana', parentId: ROOT, name: 'video.mp4', blocks: blocksOf(parts) } });
    assert.equal(start.status, 201);
    const id = start.body.uploadId;
    for (const i of [0, 1]) assert.equal((await call('ana', 'PUT', `/drive/uploads/${id}/parts/${i}`, { bytes: parts[i] })).status, 200);
    await dropMidBody(`/drive/uploads/${id}/parts/2`, 'ana', parts[2]);
    await waitFor(() => /http_client_aborts_total\{route="upload_part"\} 1/.test(drive.metrics.render()));
    const status = await call('ana', 'GET', `/drive/uploads/${id}`);
    assert.deepEqual(status.body.missing, [2, 3]);
    assert.equal(status.body.receivedBytes, 8192);
    for (const i of status.body.missing) await call('ana', 'PUT', `/drive/uploads/${id}/parts/${i}`, { bytes: parts[i] });
    const commit = await call('ana', 'POST', `/drive/uploads/${id}/commit`);
    assert.equal(commit.status, 201);
    const again = await call('ana', 'POST', `/drive/uploads/${id}/commit`);
    assert.deepEqual(again.body, commit.body, 'a retried commit returns the first answer');
    const content = await call('ana', 'GET', `/drive/ns/u.ana/nodes/${commit.body.file.id}/content`);
    assert.deepEqual(content.body, data);
    const cached = await call('ana', 'GET', `/drive/ns/u.ana/nodes/${commit.body.file.id}/content`, { headers: { 'if-none-match': content.headers.get('etag') } });
    assert.equal(cached.status, 304);
  });

  it('commit on a stale base answers 409 with the conflicted copy', async () => {
    const make = async (user, input, text) => {
      const s = await call(user, 'POST', '/drive/uploads', { json: { ...input, blocks: blocksOf([Buffer.from(text)]) } });
      await call(user, 'PUT', `/drive/uploads/${s.body.uploadId}/parts/0`, { bytes: Buffer.from(text) });
      return call(user, 'POST', `/drive/uploads/${s.body.uploadId}/commit`);
    };
    const f = (await make('ana', { ns: 'u.ana', parentId: ROOT, name: 'notes.txt' }, 'v1')).body.file;
    assert.equal((await make('ana', { ns: 'u.ana', fileId: f.id, baseVersion: 1 }, 'v2 laptop')).status, 201);
    const stale = await make('ana', { ns: 'u.ana', fileId: f.id, baseVersion: 1 }, 'v2 phone');
    assert.equal(stale.status, 409);
    assert.match(stale.body.conflictedCopy.name, /conflicted copy/);
  });

  it('two devices sync through the HTTP client, long-poll included', async () => {
    const mk = (device, seed) => new DriveClient({ transport: new HttpDriveTransport(base, 'bob', device), rand: mulberry32(seed), sleep: async () => {} });
    const laptop = mk('laptop', 1);
    const phone = mk('phone', 2);
    await laptop.start();
    await phone.start();
    const waiting = phone.waitAndSync(10_000);
    const data = randomBytes(30_000, 2);
    const r = await laptop.upload('u.bob', ROOT, 'scan.pdf', data);
    const woke = await waiting;
    assert.deepEqual(woke.changed, ['u.bob']);
    assert.deepEqual(phone.content('u.bob', r.file.id), data);
  });

  it('a long poll times out with no change, and a client that hangs up is forgotten', async () => {
    const ns = (await call('cara', 'GET', '/drive/namespaces')).body.namespaces[0];
    const quiet = await call('cara', 'GET', `/drive/notify?cursor=${ns.cursor}&timeoutMs=30`);
    assert.deepEqual(quiet.body, { changed: [], timedOut: true });
    const ac = new AbortController();
    const pending = fetch(`${base}/drive/notify?cursor=${ns.cursor}&timeoutMs=60000`, { headers: { 'x-user-id': 'cara' }, signal: ac.signal }).catch(() => null);
    await waitFor(() => drive.notifier.waiting() === 1);
    ac.abort();
    await pending;
    await waitFor(() => drive.notifier.waiting() === 0);
  });

  it('links work without an identity and stop working when removed', async () => {
    const folder = (await call('dan', 'POST', '/drive/ns/u.dan/folders', { json: { parentId: ROOT, name: 'Public' } })).body;
    const s = await call('dan', 'POST', '/drive/uploads', { json: { ns: 'u.dan', parentId: folder.id, name: 'readme.txt', blocks: blocksOf([Buffer.from('hello')]) } });
    await call('dan', 'PUT', `/drive/uploads/${s.body.uploadId}/parts/0`, { bytes: Buffer.from('hello') });
    await call('dan', 'POST', `/drive/uploads/${s.body.uploadId}/commit`);
    const link = await call('dan', 'POST', `/drive/ns/u.dan/nodes/${folder.id}/links`, { json: { role: 'viewer' } });
    assert.equal(link.status, 201);
    assert.equal((await call(null, 'GET', `/drive/links/${link.body.token}`)).body.name, 'Public');
    assert.equal((await call('eve', 'DELETE', `/drive/links/${link.body.token}`)).status, 404);
    assert.equal((await call('dan', 'DELETE', `/drive/links/${link.body.token}`)).status, 204);
    assert.equal((await call(null, 'GET', `/drive/links/${link.body.token}`)).status, 404);
  });

  it('status codes: 401 no identity, 404 no access, 403 low role, 400 bad input, 410 expired cursor', async () => {
    const folder = (await call('erin', 'POST', '/drive/ns/u.erin/folders', { json: { parentId: ROOT, name: 'Team' } })).body;
    assert.equal((await call(null, 'GET', '/drive/namespaces')).status, 401);
    assert.equal((await call('eve', 'GET', `/drive/ns/u.erin/nodes/${folder.id}`)).status, 404);
    assert.equal((await call('erin', 'PUT', `/drive/ns/u.erin/nodes/${folder.id}/permissions/finn`, { json: { role: 'viewer' } })).status, 200);
    assert.equal((await call('finn', 'PATCH', `/drive/ns/u.erin/nodes/${folder.id}`, { json: { name: 'Mine' } })).status, 403);
    assert.equal((await call('erin', 'POST', '/drive/uploads', { json: { ns: 'u.erin', parentId: ROOT, name: 'x', blocks: [{ hash: 'nope', size: 1 }] } })).status, 400);
    assert.equal((await call('erin', 'GET', '/drive/journal?cursor=u.erin:0&limit=0')).status, 400);
    for (let i = 0; i < 5; i++) await call('erin', 'POST', '/drive/ns/u.erin/folders', { json: { parentId: ROOT, name: `d${i}` } });
    drive.cluster.get('u.erin').compact(5);
    assert.equal((await call('erin', 'GET', '/drive/journal?cursor=u.erin:0')).status, 410);
    assert.equal((await call('erin', 'GET', '/drive/ns/u.erin/nodes/constructor/children')).status, 404);
  });

  it('every response carries a request id, echoed from the caller when well formed, and logged', async () => {
    const mine = await call('ana', 'GET', '/drive/quota', { headers: { 'x-request-id': 'trace-42' } });
    assert.equal(mine.headers.get('x-request-id'), 'trace-42');
    const generated = await call('ana', 'GET', '/drive/quota', { headers: { 'x-request-id': 'bad id\n' } });
    assert.match(generated.headers.get('x-request-id'), /^req-/);
    const line = logLines.find((l) => l.msg === 'request' && l.requestId === 'trace-42');
    assert.deepEqual({ route: line.route, status: line.status, method: line.method }, { route: 'quota', status: 200, method: 'GET' });
    // A line logged deep inside the service carries the id of the request that caused it.
    const committed = logLines.filter((l) => l.msg === 'upload committed');
    assert.ok(committed.length > 0);
    for (const l of committed) {
      assert.match(l.uploadId, /^up/);
      assert.ok(logLines.some((r) => r.msg === 'request' && r.route === 'upload_commit' && r.requestId === l.requestId));
    }
  });

  it('GET /metrics is Prometheus text with request, upload and storage metrics', async () => {
    const res = await fetch(`${base}/metrics`);
    assert.match(res.headers.get('content-type'), /^text\/plain; version=0.0.4/);
    const text = await res.text();
    assert.match(text, /http_requests_total\{route="upload_commit",status="201"\} \d+/);
    assert.match(text, /http_requests_total\{route="upload_commit",status="409"\} 1\n/);
    assert.match(text, /http_request_duration_seconds_bucket\{route="upload_part",le="\+Inf"\} \d+/);
    assert.match(text, /drive_uploads_total\{result="conflict"\} 1\n/);
    assert.match(text, /drive_upload_bytes_total\{kind="uploaded"\} \d+/);
    assert.match(text, /drive_permission_denied_total\{action="read"\} \d+/);
    assert.match(text, /blockstore_blocks \d+/);
    assert.doesNotMatch(text, /route="constructor"|function/);
  });
});
