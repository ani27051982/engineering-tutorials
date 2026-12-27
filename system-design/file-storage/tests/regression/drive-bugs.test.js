/**
 * Named regressions for the Drive-scale layer: each test guards against a
 * specific bug that is easy to (re)introduce, and its name says which one.
 * Several are bugs that were really made and fixed while building it.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BlockStore, sha256 } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { ErasureCode } from '../../src/durability.js';
import { driveRoute } from '../../src/drive-http.js';
import { randomBytes } from '../../src/errors.js';
import { MetadataCluster } from '../../src/metadata.js';
import { ROOT } from '../../src/namespace.js';
import { Notifier } from '../../src/notify.js';
import { QuotaService } from '../../src/quota.js';
import { routeOf } from '../../src/service.js';
import { makeDrive, pieces, uploadNow } from '../../scripts/drive-scenarios.js';

const HOUR = 3_600_000;
const blocksOf = (parts) => parts.map((p) => ({ hash: sha256(p), size: p.length }));

describe('Drive bug regressions', () => {
  it('gc_without_grace_period_deletes_a_block_uploaded_but_not_yet_committed', () => {
    const clock = new ManualClock(0);
    const store = new BlockStore({ clock });
    const { hash } = store.put(Buffer.from('on its way to a commit')); // refs 0 until the commit
    assert.equal(store.collectGarbage({ graceMs: HOUR }), 0);
    assert.equal(store.has(hash), true);
  });

  it('reuploaded_orphan_block_gets_a_fresh_grace_period', () => {
    const clock = new ManualClock(0);
    const store = new BlockStore({ clock });
    const { hash } = store.put(Buffer.from('orphan'));
    clock.advance(2 * HOUR); // long past the grace period, never referenced
    store.put(Buffer.from('orphan')); // a client is about to commit it
    assert.equal(store.collectGarbage({ graceMs: HOUR }), 0);
    assert.equal(store.has(hash), true);
  });

  it('expired_upload_session_leaks_its_quota_reservation', () => {
    const { drive, clock } = makeDrive({ uploadTtlMs: HOUR, quota: new QuotaService({ defaultLimit: 10_000 }) });
    const ns = drive.ensureUser('ana');
    drive.startUpload('ana', { ns, parentId: ROOT, name: 'a', blocks: blocksOf([Buffer.alloc(9000, 1)]) });
    clock.advance(HOUR);
    drive.collectGarbage();
    assert.equal(drive.quota.get('ana').reserved, 0);
    assert.doesNotThrow(() => drive.startUpload('ana', { ns, parentId: ROOT, name: 'b', blocks: blocksOf([Buffer.alloc(9000, 2)]) }));
  });

  it('commit_retry_after_a_lost_answer_creates_a_second_file', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const { start, result } = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a.txt', onConflict: 'rename' }, [Buffer.from('x')]);
    const retried = drive.commitUpload('ana', start.uploadId); // the client never saw the first answer
    assert.deepEqual(retried, result);
    assert.equal(drive.list('ana', ns, ROOT).length, 1);
  });

  it('dedup_by_hash_lets_a_stranger_claim_content_they_do_not_have', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const secret = pieces(randomBytes(4096, 9));
    uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'payroll.xlsx' }, secret);
    const eve = drive.startUpload('eve', { ns: drive.ensureUser('eve'), parentId: ROOT, name: 'x', blocks: blocksOf(secret) });
    assert.deepEqual(eve.missing, [0], 'eve must send the bytes');
    assert.throws(() => drive.commitUpload('eve', eve.uploadId), { status: 400 });
  });

  it('aborted_upload_tells_its_sender_later_whether_somebody_else_stores_the_block', () => {
    const missing = [true, false].map((anaStoresIt) => {
      const { drive, clock } = makeDrive({ gcGraceMs: HOUR });
      const block = Buffer.from('salary list, final version');
      if (anaStoresIt) uploadNow(drive, 'ana', { ns: drive.ensureUser('ana'), parentId: ROOT, name: 'pay.csv' }, [block]);
      const ns = drive.ensureUser('eve');
      const probe = () => drive.startUpload('eve', { ns, parentId: ROOT, name: 'x', blocks: blocksOf([block]) });
      const first = probe();
      drive.putPart('eve', first.uploadId, 0, block);
      drive.abortUpload('eve', first.uploadId);
      const again = probe();
      assert.deepEqual(again.missing, [], 'within the grace period she need not send it again');
      drive.abortUpload('eve', again.uploadId);
      clock.advance(HOUR);
      drive.collectGarbage();
      return probe().missing;
    });
    assert.deepEqual(missing, [[0], [0]], 'the same answer whether or not ana has the file');
  });

  it('dedup_claims_a_stored_block_with_a_different_size', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const block = Buffer.from('twelve bytes');
    uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, [block]);
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'b', blocks: [{ hash: sha256(block), size: 99 }] });
    assert.deepEqual(s.missing, [0]);
  });

  it('revoked_editor_can_still_commit_an_upload_started_before_the_revoke', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    drive.share('ana', ns, ROOT, 'bob', 'editor');
    const s = drive.startUpload('bob', { ns, parentId: ROOT, name: 'late.txt', blocks: blocksOf([Buffer.from('b')]) });
    drive.putPart('bob', s.uploadId, 0, Buffer.from('b'));
    drive.unshare('ana', ns, ROOT, 'bob');
    assert.throws(() => drive.commitUpload('bob', s.uploadId), { status: 404 });
    assert.equal(drive.list('ana', ns, ROOT).length, 0);
  });

  it('block_read_checks_only_the_role_and_not_that_the_block_is_in_the_file', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const open = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'open.txt' }, [Buffer.from('open')]).result.file;
    const hidden = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'hidden.txt' }, [Buffer.from('hidden')]).result.file;
    drive.share('ana', ns, open.id, 'bob', 'viewer');
    assert.throws(() => drive.readBlock('bob', ns, open.id, hidden.blocks[0]), { status: 404 });
  });

  it('case_only_rename_is_reported_as_a_name_clash_with_itself', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const f = drive.mkdir('ana', ns, ROOT, 'readme');
    assert.equal(drive.move('ana', ns, f.id, { name: 'README' }).name, 'README');
  });

  it('folder_moved_into_its_own_subfolder_disappears_from_the_tree', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const a = drive.mkdir('ana', ns, ROOT, 'A');
    const b = drive.mkdir('ana', ns, a.id, 'B');
    const c = drive.mkdir('ana', ns, b.id, 'C');
    assert.throws(() => drive.move('ana', ns, a.id, { parentId: c.id }), { status: 400 });
    assert.equal(drive.stat('ana', ns, c.id).path, '/A/B/C');
  });

  it('check_on_a_stale_replica_then_insert_creates_duplicate_paths', () => {
    const { drive } = makeDrive({ replication: 'manual' });
    const ns = drive.ensureUser('ana');
    drive.mkdir('ana', ns, ROOT, 'plan.md');
    assert.equal(drive.journal('ana', `${ns}:0`, { policy: 'any' }).entries.length, 0, 'the follower does not show it yet');
    assert.throws(() => drive.mkdir('ana', ns, ROOT, 'Plan.md'), { status: 409 });
  });

  it('follower_read_misses_the_clients_own_write_without_minSeq', () => {
    const { drive } = makeDrive({ replication: 'manual' });
    const ns = drive.ensureUser('ana');
    drive.cluster.replicate();
    const f = drive.mkdir('ana', ns, ROOT, 'mine');
    const seq = drive.cluster.get(ns).seq;
    const page = drive.journal('ana', `${ns}:0`, { minSeq: seq });
    assert.deepEqual(page.entries.map((e) => e.node.id), [f.id]);
  });

  it('cursor_ahead_of_the_journal_returns_an_empty_page_from_a_follower', () => {
    const clock = new ManualClock(0);
    const c = new MetadataCluster({ shards: 1, clock, blocks: new BlockStore({ clock }) });
    c.create('u.ana', { kind: 'user', owner: 'ana' });
    assert.throws(() => c.readJournal('u.ana', 99, { policy: 'any' }), { status: 400 });
  });

  it('quota_checked_without_a_reservation_lets_two_uploads_overshoot', () => {
    const { drive } = makeDrive({ quota: new QuotaService({ defaultLimit: 100 }) });
    const ns = drive.ensureUser('ana');
    drive.startUpload('ana', { ns, parentId: ROOT, name: 'a', blocks: blocksOf([Buffer.alloc(60, 1)]) });
    assert.throws(() => drive.startUpload('ana', { ns, parentId: ROOT, name: 'b', blocks: blocksOf([Buffer.alloc(60, 2)]) }), { status: 507 });
  });

  it('link_can_grant_edit_rights', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    assert.throws(() => drive.createLink('ana', ns, ROOT, 'editor'), { status: 400 });
    const link = drive.createLink('ana', ns, ROOT, 'viewer');
    assert.throws(() => drive.mkdir(null, ns, ROOT, 'x', { link: link.token }));
  });

  it('erasure_coding_a_block_shorter_than_k_bytes_throws_a_range_error', () => {
    const ec = new ErasureCode({ k: 6, m: 3 });
    for (const len of [0, 1, 5, 6, 7]) {
      const data = randomBytes(len, len);
      const frags = ec.encode(data).map((f, i) => (i < 3 ? null : f));
      assert.deepEqual(ec.decode(frags, len), data);
    }
  });

  it('coalesced_signals_without_jitter_wake_every_device_at_the_same_instant', () => {
    const clock = new ManualClock(0);
    const fired = [];
    const timers = { setTimeout: (fn, ms) => fired.push({ at: clock.now() + ms }), clearTimeout() {} };
    let head = 0;
    let r = 0;
    const n = new Notifier({ head: () => head, clock, timers, coalesceMs: 1000, jitter: 0.5, rand: () => (r = (r + 0.37) % 1) });
    for (let d = 0; d < 20; d++) n.subscribe({ cursors: new Map([['s1', 0]]), timeoutMs: 60_000, device: `d${d}`, onChange() {} });
    head = 1;
    n.publish('s1', 1); // every device's first signal goes out at once
    for (let d = 0; d < 20; d++) n.subscribe({ cursors: new Map([['s1', 1]]), timeoutMs: 60_000, device: `d${d}`, onChange() {} });
    fired.length = 0;
    head = 2;
    n.publish('s1', 2); // all 20 delayed: they must not share one wake-up time
    assert.equal(fired.length, 20);
    assert.ok(new Set(fired.map((f) => f.at)).size > 10);
  });

  it('one_user_holds_back_the_signals_of_another_users_device', async () => {
    const clock = new ManualClock(0);
    const cluster = new MetadataCluster({ shards: 1, clock, blocks: new BlockStore({ clock }) });
    const notifier = new Notifier({ head: (ns) => cluster.get(ns).seq, clock, coalesceMs: 60_000 });
    const { drive } = makeDrive({ clock, cluster, blocks: cluster.blocks, notifier });
    for (const u of ['ana', 'eve']) drive.mkdir(u, drive.ensureUser(u), ROOT, 'd');
    assert.deepEqual((await drive.waitForChanges('eve', ['u.eve:0'], 20, { device: 'anas-phone' })).changed, ['u.eve']);
    assert.deepEqual((await drive.waitForChanges('ana', ['u.ana:0'], 20, { device: 'anas-phone' })).changed, ['u.ana']);
  });

  it('retention_stops_at_a_namespace_that_is_being_moved', () => {
    const { drive, clock } = makeDrive({ retention: { trashMs: HOUR } });
    for (const u of ['ana', 'bob']) {
      const ns = drive.ensureUser(u);
      drive.trash(u, ns, drive.mkdir(u, ns, ROOT, 'old').id);
    }
    clock.advance(2 * HOUR);
    drive.cluster.beginMove('u.ana'); // its writes answer 503 now
    assert.equal(drive.sweep().trashPurged, 1, "bob's trash is emptied all the same");
    drive.cluster.finishMove('u.ana', drive.cluster.shardFor('u.ana'));
    assert.equal(drive.sweep().trashPurged, 1, "ana's goes in the next pass");
  });

  it('metrics_route_label_takes_any_path_segment_unbounded_cardinality', () => {
    for (const evil of ['constructor', '__proto__', 'toString', 'x'.repeat(50)]) {
      assert.equal(typeof driveRoute(['ns', 'u.a', 'nodes', 'n1', evil], 'GET'), 'string');
      assert.equal(driveRoute(['ns', 'u.a', 'nodes', 'n1', evil], 'GET'), 'node_other');
      assert.equal(driveRoute([evil], 'GET'), 'drive_other');
      assert.equal(routeOf(['files', 'f1', evil], 'GET'), 'file_other');
    }
  });
});
