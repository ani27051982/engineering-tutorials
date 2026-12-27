/**
 * Unit tests: the Drive sync client (src/drive-client.js) on an
 * in-process transport: dropped parts and resume, retries with jittered
 * backoff, offline edits and conflicted copies, an expired cursor.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DriveClient, LocalDriveTransport, retryable, withDroppedParts } from '../../src/drive-client.js';
import { StorageError, mulberry32, randomBytes } from '../../src/errors.js';
import { ROOT } from '../../src/namespace.js';
import { makeDrive } from '../../scripts/drive-scenarios.js';

const client = (drive, user, { drop, seed = 1 } = {}) => {
  const base = new LocalDriveTransport(drive, user);
  return new DriveClient({ transport: drop ? withDroppedParts(base, drop) : base, sleep: async () => {}, rand: mulberry32(seed) });
};

describe('DriveClient', () => {
  it('two devices: an upload on one appears on the other after a sync', async () => {
    const { drive } = makeDrive();
    const laptop = client(drive, 'ana');
    const phone = client(drive, 'ana', { seed: 2 });
    await laptop.start();
    await phone.start();
    const data = randomBytes(50_000, 1);
    const r = await laptop.upload('u.ana', ROOT, 'photo.raw', data);
    await phone.sync();
    assert.deepEqual(phone.content('u.ana', r.file.id), data);
    assert.equal(phone.stats.downloadedBytes, data.length);
  });

  it('a dropped part is resumed: only the missing parts are sent again', async () => {
    const { drive } = makeDrive();
    const c = client(drive, 'ana', { drop: (index, attempt) => index === 1 && attempt <= 2 });
    await c.start();
    const data = randomBytes(60_000, 2);
    const r = await c.upload('u.ana', ROOT, 'big.bin', data);
    assert.equal(r.status, 'created');
    assert.equal(c.stats.resumes, 2);
    assert.equal(c.stats.sentBytes, data.length, 'nothing was sent twice');
    assert.deepEqual(drive.readFile('ana', 'u.ana', r.file.id).data, data);
  });

  it('a second device uploading the same bytes sends nothing (de-duplicated)', async () => {
    const { drive } = makeDrive();
    const a = client(drive, 'ana');
    const b = client(drive, 'ana', { seed: 2 });
    await a.start();
    await b.start();
    const data = randomBytes(40_000, 3);
    await a.upload('u.ana', ROOT, 'one', data);
    await b.upload('u.ana', ROOT, 'two', data);
    assert.equal(b.stats.sentBytes, 0);
    assert.equal(b.stats.deduplicatedBytes, data.length);
  });

  it('an offline edit that races another edit becomes a conflicted copy, nothing is lost', async () => {
    const { drive } = makeDrive();
    const team = drive.createSharedDrive('ana', 'Team').id;
    drive.share('ana', team, ROOT, 'bob', 'editor');
    const ana = client(drive, 'ana');
    const bob = client(drive, 'bob', { seed: 2 });
    await ana.start();
    const first = await ana.upload(team, ROOT, 'plan.txt', Buffer.from('v1'));
    await ana.sync();
    await bob.start();
    ana.goOffline();
    assert.equal((await ana.save(team, first.file.id, Buffer.from('v1 + ana'))).status, 'queued');
    await bob.save(team, first.file.id, Buffer.from('v1 + bob'));
    const [replayed] = await ana.goOnline();
    assert.equal(replayed.status, 'conflict');
    await bob.sync();
    const texts = bob.nodes(team).filter((n) => n.type === 'file').map((n) => bob.content(team, n.id).toString()).sort();
    assert.deepEqual(texts, ['v1 + ana', 'v1 + bob']);
  });

  it('coming back online: a refused edit is reported and does not hold up the ones after it', async () => {
    const { drive } = makeDrive();
    const c = client(drive, 'ana');
    await c.start();
    await c.upload('u.ana', ROOT, 'plan.txt', Buffer.from('v1'));
    c.goOffline();
    await c.upload('u.ana', ROOT, 'plan.txt', Buffer.from('other'), { onConflict: 'fail' });
    await c.upload('u.ana', ROOT, 'notes.txt', Buffer.from('notes'));
    const results = await c.goOnline();
    assert.deepEqual(results.map((r) => r.status), ['refused', 'created']);
    assert.deepEqual([results[0].code, results[0].error], [409, '"plan.txt" already exists in this folder']);
    assert.equal(drive.openUploads(), 0);
    assert.equal(drive.quota.get('ana').reserved, 0);
    assert.equal(c.nodes('u.ana').length, 2);
  });

  it('coming back online too early: the edit stays queued and the client stays offline', async () => {
    const { drive } = makeDrive();
    const down = { now: false };
    const local = new LocalDriveTransport(drive, 'ana');
    const transport = new Proxy(local, {
      get: (t, prop) => async (...args) => {
        if (down.now) throw Object.assign(new Error('no route to host'), { code: 'EHOSTUNREACH' });
        return t[prop](...args);
      },
    });
    const c = new DriveClient({ transport, sleep: async () => {}, rand: mulberry32(1) });
    await c.start();
    c.goOffline();
    await c.upload('u.ana', ROOT, 'a.txt', Buffer.from('a'));
    down.now = true;
    await assert.rejects(c.goOnline(), /no route/);
    assert.deepEqual(await c.upload('u.ana', ROOT, 'b.txt', Buffer.from('b')), { status: 'queued', pending: 2 });
    down.now = false;
    assert.deepEqual((await c.goOnline()).map((r) => r.file.name), ['a.txt', 'b.txt']);
  });

  it('an upload that keeps failing gives its quota back, and a failing abort does not hide the error', async () => {
    const { drive } = makeDrive();
    const c = client(drive, 'ana', { drop: () => true });
    await c.start();
    await assert.rejects(c.upload('u.ana', ROOT, 'a', Buffer.from('a')), /did not complete/);
    assert.equal(drive.quota.get('ana').reserved, 0);
    const base = new LocalDriveTransport(drive, 'ana');
    base.commitUpload = async () => { throw new StorageError(404, 'not found'); };
    base.abortUpload = async () => { throw new Error('gone too'); };
    const d = new DriveClient({ transport: base, sleep: async () => {} });
    await d.start();
    await assert.rejects(d.upload('u.ana', ROOT, 'b', Buffer.from('b')), { status: 404 });
  });

  it('a cursor expired by compaction triggers a fresh listing (410 -> resync)', async () => {
    const { drive } = makeDrive();
    const c = client(drive, 'ana');
    await c.start();
    for (let i = 0; i < 10; i++) drive.mkdir('ana', 'u.ana', ROOT, `d${i}`);
    drive.cluster.get('u.ana').compact(8);
    await c.sync();
    assert.equal(c.nodes('u.ana').length, 10);
    assert.deepEqual(c.cursors(), ['u.ana:10']);
  });

  it('waitAndSync pulls only after a change signal', async () => {
    const { drive } = makeDrive();
    const c = client(drive, 'ana');
    await c.start();
    const waiting = c.waitAndSync(60_000);
    drive.mkdir('ana', 'u.ana', ROOT, 'New');
    const r = await waiting;
    assert.deepEqual(r, { changed: ['u.ana'], applied: 1 });
  });

  it('backoff is full jitter under a cap; only transient errors are retried', () => {
    const c = new DriveClient({ transport: {}, rand: () => 0.999, baseBackoffMs: 100, maxBackoffMs: 1000 });
    assert.equal(c.backoff(1), 199);
    assert.equal(c.backoff(10), 999);
    assert.equal(retryable(new StorageError(503, 'x')), true);
    assert.equal(retryable(new StorageError(429, 'x')), true);
    assert.equal(retryable(new StorageError(409, 'x')), false);
    assert.equal(retryable(Object.assign(new Error('reset'), { code: 'ECONNRESET' })), true);
  });
});
