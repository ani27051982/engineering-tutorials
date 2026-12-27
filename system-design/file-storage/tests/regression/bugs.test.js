/**
 * Named regressions: each test guards against a specific bug that is easy
 * to reintroduce. The test name says which one.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BlockStore, sha256 } from '../../src/blockstore.js';
import { RollingHash, WINDOW, cdcChunks, windowHash } from '../../src/chunking.js';
import { ManualClock } from '../../src/clock.js';
import { StorageError, counterIds, randomBytes } from '../../src/errors.js';
import { FileService, conflictedCopyName } from '../../src/files.js';
import { buildApp } from '../../src/index.js';
import { createServer, versionParam } from '../../src/service.js';
import { LocalTransport, SyncClient } from '../../src/sync.js';
import { START_MS } from '../../scripts/scenarios.js';

const status = (code) => (err) => err instanceof StorageError && err.status === code;
const service = () => new FileService({ clock: new ManualClock(START_MS), ids: counterIds('f') });

describe('bug regressions', () => {
  it('rolling_hash_subtracts_the_byte_leaving_the_window', () => {
    // Forgetting the subtraction makes the hash depend on the whole prefix,
    // so boundaries stop being content-defined.
    const data = randomBytes(WINDOW * 3, 1);
    const h = new RollingHash();
    for (const b of data) h.push(b);
    assert.equal(h.value, windowHash(data.subarray(data.length - WINDOW)));
  });

  it('cdc_hash_is_not_reset_at_each_chunk_start', () => {
    // Resetting the hash per chunk makes a boundary depend on where the
    // previous chunk started, so one insert shifts every later boundary
    // (fixed-size behaviour in disguise).
    const opts = { minSize: 256, avgSize: 1024, maxSize: 8192 };
    const data = randomBytes(60_000, 2);
    const edited = Buffer.concat([Buffer.from('x'), data]);
    const ends = (d, shift) => cdcChunks(d, opts).map((c) => c.offset + c.length - shift);
    const before = new Set(ends(data, 0));
    const kept = ends(edited, 1).filter((e) => before.has(e)).length;
    assert.ok(kept >= before.size - 2, `${kept} of ${before.size} boundaries survived`);
  });

  it('cdc_blocks_are_capped_on_data_with_no_boundary', () => {
    // Periodic content (zeros, repeated text) may never hit the boundary
    // pattern; without maxSize the whole file would be one block.
    const text = Buffer.from('abc'.repeat(50_000));
    assert.ok(cdcChunks(text, { minSize: 512, avgSize: 2048, maxSize: 8192 }).every((c) => c.length <= 8192));
  });

  it('server_recomputes_block_hash_instead_of_trusting_the_client', () => {
    // Otherwise a client could store garbage under the hash of someone
    // else's block and corrupt every file that contains it.
    const s = service();
    const victim = Buffer.from('payroll row');
    assert.throws(() => s.putBlock('mallory', Buffer.from('garbage'), sha256(victim)), status(400));
    assert.equal(s.blocks.has(sha256(victim)), false);
  });

  it('missing_blocks_does_not_reveal_other_users_blocks', () => {
    // A global answer would let anyone test whether some user stores a file.
    const s = service();
    const { hash } = s.putBlock('ana', Buffer.from('ana only'));
    assert.deepEqual(s.missingBlocks('eve', [hash]), [hash]);
  });

  it('commit_cannot_reference_a_block_the_user_never_had', () => {
    // Knowing a hash is not owning the bytes: committing it would then let
    // the attacker download them.
    const s = service();
    const { hash } = s.putBlock('ana', Buffer.from('secret'));
    assert.throws(() => s.create('eve', { name: 'stolen', blocks: [hash], size: 6 }), status(400));
    assert.throws(() => s.readBlock('eve', hash), status(404));
  });

  it('stale_save_never_overwrites_a_newer_version', () => {
    // The lost-update bug: last writer wins and bob's edit silently disappears.
    const s = service();
    const put = (u, t) => ({ blocks: [s.putBlock(u, Buffer.from(t)).hash], size: t.length });
    const f = s.create('ana', { name: 'a.txt', ...put('ana', 'v1') });
    s.share('ana', f.id, 'bob', 'editor');
    s.commit('bob', f.id, { baseVersion: 1, ...put('bob', 'bob v2') });
    const r = s.commit('ana', f.id, { baseVersion: 1, ...put('ana', 'ana v2') });
    assert.equal(r.status, 'conflict');
    assert.equal(s.read('ana', f.id).toString(), 'bob v2');
    assert.equal(s.read('ana', r.conflictedCopy.id).toString(), 'ana v2');
  });

  it('identical_concurrent_edits_are_not_a_conflict', () => {
    const s = service();
    const put = (u, t) => ({ blocks: [s.putBlock(u, Buffer.from(t)).hash], size: t.length });
    const f = s.create('ana', { name: 'a', ...put('ana', 'v1') });
    s.share('ana', f.id, 'bob', 'editor');
    s.commit('ana', f.id, { baseVersion: 1, ...put('ana', 'fixed typo') });
    assert.equal(s.commit('bob', f.id, { baseVersion: 1, ...put('bob', 'fixed typo') }).status, 'unchanged');
    assert.equal(s.list('ana').length, 1);
  });

  it('no_access_is_404_not_403_so_ids_cannot_be_probed', () => {
    const s = service();
    const f = s.create('ana', { name: 'a', blocks: [], size: 0 });
    assert.throws(() => s.describe('eve', f.id), status(404));
    assert.throws(() => s.describe('eve', 'f404'), status(404));
  });

  it('revoked_user_loses_access_to_the_blocks_too', () => {
    const s = service();
    const f = s.create('ana', { name: 'a', blocks: [s.putBlock('ana', Buffer.from('x')).hash], size: 1 });
    s.share('ana', f.id, 'cara', 'viewer');
    assert.equal(s.readBlock('cara', f.blocks[0]).toString(), 'x');
    s.unshare('ana', f.id, 'cara');
    assert.throws(() => s.readBlock('cara', f.blocks[0]), status(404));
  });

  it('conflicted_copy_name_keeps_the_extension_and_hidden_files', () => {
    // Appending after the extension ("a.txt (copy)") breaks file
    // associations; splitting ".bashrc" at its dot gives an empty name.
    assert.equal(conflictedCopyName('a.txt', 'bob', START_MS), "a (bob's conflicted copy 2026-03-02).txt");
    assert.equal(conflictedCopyName('.bashrc', 'bob', START_MS), ".bashrc (bob's conflicted copy 2026-03-02)");
  });

  it('client_uploads_a_block_repeated_in_one_file_once', async () => {
    const s = service();
    const block = Buffer.alloc(8192, 7);
    // Fixed 4 KiB blocks of a constant byte: all four blocks are identical.
    const client = new SyncClient({ transport: new LocalTransport(s, 'ana'), chunking: { mode: 'fixed', size: 4096 } });
    const { stats } = await client.upload('zeros', Buffer.concat([block, block]));
    assert.deepEqual([stats.blocks, stats.uploadedBlocks, stats.uploadedBytes], [4, 1, 4096]);
    assert.equal(s.blocks.stats().duplicatePuts, 0);
  });

  it('client_keeps_its_base_version_after_a_conflict', async () => {
    // Moving the base to the server's head would make the next save
    // overwrite the other person's version without a conflict.
    const s = service();
    const ana = new SyncClient({ transport: new LocalTransport(s, 'ana') });
    const bob = new SyncClient({ transport: new LocalTransport(s, 'bob') });
    const { file } = await ana.upload('a', Buffer.from('base'));
    s.share('ana', file.id, 'bob', 'editor');
    await bob.pull(file.id);
    await bob.save(file.id, Buffer.from('bob'));
    await ana.save(file.id, Buffer.from('ana'));
    assert.equal((await ana.save(file.id, Buffer.from('ana again'))).status, 'conflict');
  });

  it('garbage_collection_keeps_blocks_of_old_versions', () => {
    const s = service();
    const v1 = s.putBlock('ana', Buffer.from('old')).hash;
    const f = s.create('ana', { name: 'a', blocks: [v1], size: 3 });
    s.commit('ana', f.id, { baseVersion: 1, blocks: [s.putBlock('ana', Buffer.from('new')).hash], size: 3 });
    s.putBlock('ana', Buffer.from('never committed'));
    assert.equal(s.blocks.collectGarbage(), 1);
    assert.equal(s.read('ana', f.id, 1).toString(), 'old');
  });

  it('block_store_dedups_identical_blocks_from_different_users', () => {
    const b = new BlockStore();
    b.put(Buffer.from('same'));
    b.put(Buffer.from('same'));
    assert.equal(b.stats().blocks, 1);
  });

  it('version_query_is_parsed_strictly', () => {
    // parseInt("2abc") is 2 and Number("") is 0: garbage must not become a version.
    const p = (q) => versionParam(new URLSearchParams(q), 'version');
    assert.equal(p(''), undefined);
    assert.equal(p('version=12'), 12);
    for (const q of ['version=', 'version=0', 'version=2abc', 'version=1.5', 'version=-1', 'version=01']) {
      assert.throws(() => p(q), status(400), q);
    }
  });

  it('sender_learns_that_a_block_outlived_garbage_collection_because_somebody_else_uses_it', () => {
    const HOUR = 3_600_000;
    const answers = [true, false].map((anaStoresIt) => {
      const clock = new ManualClock(START_MS);
      const files = buildApp({ clock });
      const block = Buffer.from('salary list, final version');
      const hash = sha256(block);
      if (anaStoresIt) files.create('ana', { name: 'pay.csv', blocks: [files.putBlock('ana', block).hash], size: block.length });
      files.putBlock('eve', block); // never committed
      clock.advance(HOUR);
      files.collectGarbage({ graceMs: HOUR });
      return [files.missingBlocks('eve', [hash]), files.putBlock('eve', block).created];
    });
    assert.deepEqual(answers[0], answers[1], 'the same answers whether or not ana has the file');
    assert.equal(answers[0][1], true);
  });

  it('simple_upload_by_a_viewer_stores_no_blocks', async () => {
    // Checking the role only at commit time would let a viewer fill the
    // block store (and their own "uploaded" set) before being refused.
    const files = buildApp({ clock: new ManualClock(START_MS) });
    const f = files.create('ana', { name: 'a', blocks: [], size: 0 });
    files.share('ana', f.id, 'cara', 'viewer');
    const server = createServer(files);
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    try {
      const res = await fetch(`http://127.0.0.1:${server.address().port}/files/${f.id}/content?baseVersion=1`, {
        method: 'PUT', headers: { 'x-user-id': 'cara', 'content-type': 'application/octet-stream' }, body: randomBytes(50_000, 3),
      });
      assert.equal(res.status, 403);
      assert.equal(files.blocks.stats().blocks, 0);
    } finally {
      await new Promise((resolve) => server.close(resolve));
    }
  });
});
