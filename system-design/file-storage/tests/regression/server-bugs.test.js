/**
 * Named regressions of the running server: what it answers over HTTP, what
 * its maintenance timer does and what its options reach. Each of these was
 * a real gap: the service classes could do it (or had the leak) and no test
 * looked at the server.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { DriveClient, HttpDriveTransport } from '../../src/drive-client.js';
import { counterIds, mulberry32, randomBytes } from '../../src/errors.js';
import { buildDrive } from '../../src/index.js';
import { ROOT } from '../../src/namespace.js';
import { createServer } from '../../src/service.js';
import { START_MS } from '../../scripts/scenarios.js';
import { uploadNow } from '../../scripts/drive-scenarios.js';

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const cleanups = [];
after(async () => {
  for (const fn of cleanups) await fn();
});

async function start(options = {}) {
  const clock = new ManualClock(START_MS);
  const built = buildDrive({ clock, linkTokens: counterIds('link'), ...options });
  const server = createServer(built.files, { drive: built.drive, metrics: built.metrics, logger: built.logger });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  cleanups.push(() => {
    built.stop();
    server.closeAllConnections();
    return new Promise((resolve) => server.close(resolve));
  });
  const base = `http://127.0.0.1:${server.address().port}`;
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
    return { status: res.status, body: type.includes('json') ? await res.json() : Buffer.from(await res.arrayBuffer()) };
  };
  return { ...built, clock, base, call };
}

/** Polls a condition for up to five seconds of real time (a busy machine runs timers late). */
const eventually = async (check, what) => {
  for (let i = 0; i < 1000; i++) {
    if (check()) return;
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.fail(`${what} did not happen`);
};

const httpClient = (base, user, device) => new DriveClient({ transport: new HttpDriveTransport(base, user, device), rand: mulberry32(1), sleep: async () => {} });

describe('server bug regressions', () => {
  it('put_block_answers_200_when_another_user_already_stored_the_block', async () => {
    const { call } = await start();
    const block = Buffer.from('salary list, final version');
    const path = `/blocks/${sha256(block)}`;
    const alone = await call('eve', 'PUT', `/blocks/${sha256(Buffer.from('nobody else has this'))}`, { bytes: Buffer.from('nobody else has this') });
    assert.equal((await call('ana', 'PUT', path, { bytes: block })).status, 201);
    const eve = await call('eve', 'PUT', path, { bytes: block });
    assert.deepEqual([eve.status, eve.body.created], [alone.status, alone.body.created], "eve's answer must not depend on ana");
    assert.equal((await call('eve', 'PUT', path, { bytes: block })).status, 200, 'her own second send is a duplicate');
  });

  it('health_counts_blocks_for_anybody_who_asks', async () => {
    const { call } = await start();
    const block = Buffer.from('is this stored already?');
    await call('ana', 'PUT', `/blocks/${sha256(block)}`, { bytes: block });
    const before = (await call(null, 'GET', '/health')).body;
    await call('eve', 'PUT', `/blocks/${sha256(block)}`, { bytes: block });
    assert.deepEqual((await call(null, 'GET', '/health')).body, before);
  });

  it('http_client_reports_a_name_clash_as_a_saved_file', async () => {
    const { base, drive } = await start();
    const laptop = httpClient(base, 'ana', 'laptop');
    await laptop.start();
    await laptop.upload('u.ana', ROOT, 'plan.txt', Buffer.from('first'));
    await assert.rejects(laptop.upload('u.ana', ROOT, 'plan.txt', Buffer.from('second'), { onConflict: 'fail' }), { status: 409 });
    await laptop.sync(); // its own cursor still works
    assert.equal(laptop.nodes('u.ana').length, 1);
    assert.equal(drive.quota.get('ana').used, 5);
  });

  it('refused_upload_stays_open_and_keeps_its_quota', async () => {
    const { base, drive } = await start();
    const laptop = httpClient(base, 'ana', 'laptop');
    await laptop.start();
    await laptop.upload('u.ana', ROOT, 'plan.txt', Buffer.from('first'));
    await laptop.upload('u.ana', ROOT, 'plan.txt', Buffer.from('second'), { onConflict: 'fail' }).catch(() => {});
    assert.equal(drive.openUploads(), 0);
    assert.equal(drive.quota.get('ana').reserved, 0);
  });

  it('server_timer_never_empties_the_trash_or_drops_old_versions', async () => {
    const { drive, clock, metrics } = await start({ gcEveryMs: 5 });
    const ns = drive.ensureUser('ana');
    const f = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'draft.txt' }, [randomBytes(1000, 1)]).result.file;
    uploadNow(drive, 'ana', { ns, fileId: f.id, baseVersion: 1 }, [randomBytes(1000, 2)]);
    const old = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'old.txt' }, [randomBytes(1000, 3)]).result.file;
    drive.trash('ana', ns, old.id);
    assert.equal(drive.quota.get('ana').used, 3000);
    clock.advance(31 * DAY);
    await eventually(() => drive.quota.get('ana').used === 1000, 'retention');
    assert.equal(drive.versions('ana', ns, f.id).length, 1, 'the newest version always stays');
    assert.throws(() => drive.restore('ana', ns, old.id), { status: 404 });
    clock.advance(2 * HOUR); // past the grace period
    await eventually(() => drive.blocks.stats().blocks === 1, 'collection of the freed blocks');
    assert.match(metrics.render(), /drive_retention_versions_dropped_total 1\n/);
    assert.match(metrics.render(), /drive_retention_trash_purged_total 1\n/);
  });

  it('server_timer_never_collects_the_core_stores_unused_blocks', async () => {
    const { files, clock, call } = await start({ gcEveryMs: 5 });
    const block = Buffer.from('uploaded, never committed');
    await call('ana', 'PUT', `/blocks/${sha256(block)}`, { bytes: block });
    await call('ana', 'POST', '/files/upload?name=kept.txt', { bytes: Buffer.from('kept') });
    clock.advance(2 * HOUR);
    await eventually(() => files.blocks.stats().blocks === 1, 'collection');
    assert.equal((await call('ana', 'GET', '/files/f1/content')).body.toString(), 'kept');
  });

  it('server_has_no_option_to_group_notifications', async () => {
    const { drive, call } = await start({ notifyCoalesceMs: 60_000 });
    assert.equal(drive.notifier.coalesceMs, 60_000);
    const poll = (device, cursor) => call('ana', 'GET', `/drive/notify?cursor=u.ana:${cursor}&timeoutMs=50`, { headers: { 'x-device-id': device } });
    await call('ana', 'POST', '/drive/ns/u.ana/folders', { json: { parentId: ROOT, name: 'a' } });
    assert.deepEqual((await poll('phone', 0)).body.changed, ['u.ana'], 'the first signal goes out at once');
    assert.deepEqual((await poll('phone', 0)).body.changed, [], 'the second one waits for the minute to pass');
    assert.deepEqual((await poll('laptop', 0)).body.changed, ['u.ana'], 'each device has its own minute');
  });

  it('link_to_a_folder_cannot_be_opened_over_http', async () => {
    const { drive, call } = await start();
    const ns = drive.ensureUser('ana');
    const work = drive.mkdir('ana', ns, ROOT, 'Work');
    const pub = drive.mkdir('ana', ns, work.id, 'Public');
    const sub = drive.mkdir('ana', ns, pub.id, 'Photos');
    const file = uploadNow(drive, 'ana', { ns, parentId: sub.id, name: 'a.txt' }, [Buffer.from('hello')]).result.file;
    const secret = uploadNow(drive, 'ana', { ns, parentId: work.id, name: 'secret.txt' }, [Buffer.from('secret')]).result.file;
    const { token } = drive.createLink('ana', ns, pub.id, 'viewer');
    const get = (path) => call(null, 'GET', `/drive/links/${token}${path}`);
    assert.deepEqual((await get('/children')).body.children.map((n) => n.name), ['Photos']);
    assert.deepEqual((await get(`/nodes/${sub.id}/children`)).body.children.map((n) => n.name), ['a.txt']);
    assert.equal((await get(`/nodes/${file.id}`)).body.path, '/Public/Photos/a.txt', 'no folder above the link is named');
    assert.equal((await get(`/nodes/${file.id}/content`)).body.toString(), 'hello');
    for (const id of [secret.id, work.id, ROOT, 'n999']) {
      assert.equal((await get(`/nodes/${id}`)).status, 404, `${id} is outside the link`);
      assert.equal((await get(`/nodes/${id}/children`)).status, 404);
      assert.equal((await get(`/nodes/${id}/content`)).status, 404);
    }
  });

  it('commenter_link_cannot_comment_over_http', async () => {
    const { drive, call } = await start();
    const ns = drive.ensureUser('ana');
    const docs = drive.mkdir('ana', ns, ROOT, 'Docs');
    const file = uploadNow(drive, 'ana', { ns, parentId: docs.id, name: 'spec.md' }, [Buffer.from('# spec')]).result.file;
    const viewer = drive.createLink('ana', ns, docs.id, 'viewer').token;
    const commenter = drive.createLink('ana', ns, docs.id, 'commenter').token;
    const say = (user, token, text) => call(user, 'POST', `/drive/links/${token}/nodes/${file.id}/comments`, { json: { text } });
    const first = await say(null, commenter, 'looks good');
    assert.deepEqual([first.status, first.body.by], [201, 'anonymous']);
    assert.equal((await say('bob', commenter, 'one typo')).body.by, 'bob');
    assert.equal((await say(null, viewer, 'me too')).status, 403);
    const read = await call(null, 'GET', `/drive/links/${commenter}/nodes/${file.id}/comments`);
    assert.deepEqual(read.body.comments.map((c) => c.text), ['looks good', 'one typo']);
    assert.equal((await call(null, 'GET', `/drive/links/${viewer}/nodes/${file.id}/comments`)).status, 403);
    assert.equal((await call('ana', 'GET', `/drive/ns/${ns}/nodes/${file.id}/comments`)).body.comments.length, 2);
  });
});
