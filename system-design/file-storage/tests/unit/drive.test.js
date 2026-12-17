/**
 * Unit tests: the Drive service (src/drive.js) in process on a manual
 * clock: resumable uploads, idempotent commits, expiry and garbage
 * collection with a grace period, the de-duplication rule, permissions on
 * every read, quotas and retention.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { randomBytes } from '../../src/errors.js';
import { ROOT } from '../../src/namespace.js';
import { QuotaService } from '../../src/quota.js';
import { makeDrive, pieces, uploadNow } from '../../scripts/drive-scenarios.js';

const HOUR = 3_600_000;
const describeBlocks = (parts) => parts.map((p) => ({ hash: sha256(p), size: p.length }));

describe('resumable uploads', () => {
  it('start lists parts with offsets; parts arrive in any order; commit creates the file', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const data = randomBytes(10_000, 1);
    const parts = pieces(data);
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a.bin', blocks: describeBlocks(parts) });
    assert.deepEqual(s.parts.map((p) => p.offset), [0, 4096, 8192]);
    assert.deepEqual(s.missing, [0, 1, 2]);
    drive.putPart('ana', s.uploadId, 2, parts[2]);
    drive.putPart('ana', s.uploadId, 0, parts[0]);
    assert.deepEqual(drive.uploadStatus('ana', s.uploadId).missing, [1]);
    drive.putPart('ana', s.uploadId, 1, parts[1]);
    const r = drive.commitUpload('ana', s.uploadId);
    assert.equal(r.status, 'created');
    assert.deepEqual(drive.readFile('ana', ns, r.file.id).data, data);
  });

  it('commit with parts missing is refused (400) and changes nothing', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const parts = pieces(randomBytes(9000, 2));
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a.bin', blocks: describeBlocks(parts) });
    drive.putPart('ana', s.uploadId, 0, parts[0]);
    assert.throws(() => drive.commitUpload('ana', s.uploadId), { status: 400 });
    assert.equal(drive.list('ana', ns, ROOT).length, 0);
    assert.equal(drive.cluster.get(ns).seq, 0);
  });

  it('a part with the wrong size or hash is refused and not stored', () => {
    const { drive, blocks } = makeDrive();
    const ns = drive.ensureUser('ana');
    const parts = pieces(randomBytes(5000, 3));
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a.bin', blocks: describeBlocks(parts) });
    assert.throws(() => drive.putPart('ana', s.uploadId, 0, parts[0].subarray(1)), { status: 400 });
    const bad = Buffer.from(parts[0]);
    bad[10] ^= 0xff;
    assert.throws(() => drive.putPart('ana', s.uploadId, 0, bad), { status: 400 });
    assert.equal(blocks.stats().blocks, 0);
    assert.throws(() => drive.putPart('ana', s.uploadId, 7, parts[0]), { status: 400 });
  });

  it('only the user who started a session can see or use it (404 for others)', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a.bin', blocks: describeBlocks([Buffer.from('x')]) });
    assert.throws(() => drive.uploadStatus('bob', s.uploadId), { status: 404 });
    assert.throws(() => drive.putPart('bob', s.uploadId, 0, Buffer.from('x')), { status: 404 });
  });

  it('a retried commit returns the first result and writes one journal entry', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const { start, result } = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a.txt' }, [Buffer.from('hi')]);
    assert.deepEqual(drive.commitUpload('ana', start.uploadId), result);
    assert.equal(drive.cluster.get(ns).seq, 1);
    assert.throws(() => drive.putPart('ana', start.uploadId, 0, Buffer.from('hi')), { status: 409 });
  });

  it('an idle session expires after the TTL (410) and gives back its quota; activity extends it', () => {
    const { drive, clock } = makeDrive({ uploadTtlMs: HOUR });
    const ns = drive.ensureUser('ana');
    const parts = pieces(randomBytes(9000, 4));
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a.bin', blocks: describeBlocks(parts) });
    clock.advance(50 * 60_000);
    drive.putPart('ana', s.uploadId, 0, parts[0]); // extends to 50 + 60 minutes
    clock.advance(50 * 60_000);
    drive.putPart('ana', s.uploadId, 1, parts[1]);
    assert.equal(drive.quota.get('ana').reserved, 9000);
    clock.advance(HOUR);
    assert.throws(() => drive.putPart('ana', s.uploadId, 2, parts[2]), { status: 410 });
    assert.throws(() => drive.commitUpload('ana', s.uploadId), { status: 410 });
    assert.equal(drive.quota.get('ana').reserved, 0);
  });

  it('abort releases blocks and quota; aborting twice is 409', () => {
    const { drive, blocks } = makeDrive({ gcGraceMs: 0 });
    const ns = drive.ensureUser('ana');
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a', blocks: describeBlocks([Buffer.from('abc')]) });
    drive.putPart('ana', s.uploadId, 0, Buffer.from('abc'));
    drive.abortUpload('ana', s.uploadId);
    assert.throws(() => drive.abortUpload('ana', s.uploadId), { status: 409 });
    assert.equal(drive.quota.get('ana').reserved, 0);
    assert.equal(drive.collectGarbage().blocksCollected, 1);
    assert.equal(blocks.stats().blocks, 0);
  });
});

describe('garbage collection with a grace period', () => {
  it('blocks of an expired session survive the grace period, then go', () => {
    const { drive, clock, blocks } = makeDrive({ uploadTtlMs: HOUR, gcGraceMs: 10 * 60_000 });
    const ns = drive.ensureUser('ana');
    const s = drive.startUpload('ana', { ns, parentId: ROOT, name: 'a', blocks: describeBlocks([Buffer.from('abc'), Buffer.from('def')]) });
    drive.putPart('ana', s.uploadId, 0, Buffer.from('abc'));
    clock.advance(HOUR);
    assert.deepEqual(drive.collectGarbage(), { expired: 1, blocksCollected: 0 });
    clock.advance(9 * 60_000);
    assert.equal(drive.collectGarbage().blocksCollected, 0);
    clock.advance(60_000);
    assert.equal(drive.collectGarbage().blocksCollected, 1);
    assert.equal(blocks.stats().blocks, 0);
  });

  it('blocks referenced by a file are never collected', () => {
    const { drive, clock, blocks } = makeDrive({ gcGraceMs: 0 });
    const ns = drive.ensureUser('ana');
    uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, [Buffer.from('keep')]);
    clock.advance(1000 * HOUR);
    drive.collectGarbage();
    assert.equal(blocks.stats().blocks, 1);
  });
});

describe('de-duplication', () => {
  it('the same user, and members who can read the block, skip sending it', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const team = drive.createSharedDrive('ana', 'Team').id;
    drive.share('ana', team, ROOT, 'bob', 'editor');
    const parts = pieces(randomBytes(8192, 5));
    uploadNow(drive, 'ana', { ns: team, parentId: ROOT, name: 'a.bin' }, parts);
    const again = drive.startUpload('ana', { ns, parentId: ROOT, name: 'copy.bin', blocks: describeBlocks(parts) });
    assert.equal(again.missing.length, 0);
    const bob = drive.startUpload('bob', { ns: drive.ensureUser('bob'), parentId: ROOT, name: 'b.bin', blocks: describeBlocks(parts) });
    assert.equal(bob.deduplicatedBytes, 8192);
  });

  it('a stranger who only knows the hashes must send the bytes (no existence leak)', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const parts = pieces(randomBytes(8192, 6));
    uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'secret.bin' }, parts);
    const eve = drive.startUpload('eve', { ns: drive.ensureUser('eve'), parentId: ROOT, name: 'x', blocks: describeBlocks(parts) });
    assert.equal(eve.deduplicatedBytes, 0);
    assert.deepEqual(eve.missing, [0, 1]);
  });

  it('a copy uploads nothing and counts the bytes as de-duplicated', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const parts = pieces(randomBytes(20_000, 7));
    const a = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, parts);
    const b = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'b' }, parts);
    assert.equal(a.sent, 20_000);
    assert.equal(b.sent, 0);
    assert.equal(drive.stats.deduplicatedBytes, 20_000);
  });
});

describe('permissions', () => {
  const tree = () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const folder = drive.mkdir('ana', ns, ROOT, 'Shared');
    const file = uploadNow(drive, 'ana', { ns, parentId: folder.id, name: 'f.txt' }, [Buffer.from('content')]).result.file;
    return { drive, ns, folder, file };
  };

  it('no access is 404 (not 403), so ids cannot be probed; too low a role is 403', () => {
    const { drive, ns, folder, file } = tree();
    assert.throws(() => drive.stat('eve', ns, file.id), { status: 404 });
    drive.share('ana', ns, folder.id, 'bob', 'viewer');
    assert.equal(drive.stat('bob', ns, file.id).name, 'f.txt');
    assert.throws(() => drive.move('bob', ns, file.id, { name: 'x' }), { status: 403 });
    assert.throws(() => drive.startUpload('bob', { ns, parentId: folder.id, name: 'y', blocks: [] }), { status: 403 });
  });

  it('every block read checks the role and that the block belongs to the file', () => {
    const { drive, ns, file } = tree();
    const other = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'other.txt' }, [Buffer.from('private')]).result.file;
    drive.share('ana', ns, file.id, 'bob', 'viewer');
    assert.equal(drive.readBlock('bob', ns, file.id, file.blocks[0]).toString(), 'content');
    assert.throws(() => drive.readBlock('bob', ns, file.id, other.blocks[0]), { status: 404 });
    assert.throws(() => drive.readBlock('bob', ns, other.id, other.blocks[0]), { status: 404 });
  });

  it('editors share, but never above their own role; commenters cannot share', () => {
    const { drive, ns, folder, file } = tree();
    drive.share('ana', ns, folder.id, 'bob', 'editor');
    drive.share('bob', ns, file.id, 'cara', 'commenter');
    assert.throws(() => drive.share('cara', ns, file.id, 'dan', 'viewer'), { status: 403 });
    assert.throws(() => drive.share('bob', ns, file.id, 'dan', 'owner'), { status: 403 });
  });

  it('a revoked grant stops block reads and an upload in flight at commit', () => {
    const { drive, ns, folder, file } = tree();
    drive.share('ana', ns, folder.id, 'bob', 'editor');
    const s = drive.startUpload('bob', { ns, fileId: file.id, baseVersion: 1, blocks: describeBlocks([Buffer.from('bob was here')]) });
    drive.putPart('bob', s.uploadId, 0, Buffer.from('bob was here'));
    drive.unshare('ana', ns, folder.id, 'bob');
    assert.throws(() => drive.readBlock('bob', ns, file.id, file.blocks[0]), { status: 404 });
    assert.throws(() => drive.commitUpload('bob', s.uploadId), { status: 404 });
    assert.equal(drive.versions('ana', ns, file.id).length, 1);
  });

  it('links: read and list inside the linked folder, nothing outside, gone when removed', () => {
    const { drive, ns, folder, file } = tree();
    const link = drive.createLink('ana', ns, folder.id, 'viewer');
    assert.equal(drive.readFile(null, ns, file.id, { link: link.token }).data.toString(), 'content');
    assert.throws(() => drive.list(null, ns, ROOT, { link: link.token }), { status: 404 });
    assert.throws(() => drive.createLink('ana', ns, folder.id, 'editor'), { status: 400 });
    drive.removeLink('ana', link.token);
    assert.throws(() => drive.readFile(null, ns, file.id, { link: link.token }), { status: 404 });
  });

  it('only a grant on the root makes a namespace syncable', () => {
    const { drive, ns, folder } = tree();
    drive.share('ana', ns, folder.id, 'bob', 'editor');
    assert.deepEqual(drive.namespacesOf('bob').map((x) => x.id), ['u.bob']);
    assert.throws(() => drive.journal('bob', `${ns}:0`), { status: 404 });
    drive.share('ana', ns, ROOT, 'bob', 'viewer');
    assert.deepEqual(drive.namespacesOf('bob').map((x) => x.id), ['u.ana', 'u.bob']);
    assert.equal(drive.journal('bob', `${ns}:0`).entries.length > 0, true);
  });
});

describe('quotas, trash and retention', () => {
  it('the namespace owner pays, also for uploads by editors', () => {
    const { drive } = makeDrive();
    const team = drive.createSharedDrive('ana', 'Team').id;
    drive.share('ana', team, ROOT, 'bob', 'editor');
    uploadNow(drive, 'bob', { ns: team, parentId: ROOT, name: 'b' }, [Buffer.from('12345')]);
    assert.equal(drive.quota.get('ana').used, 5);
    assert.equal(drive.quota.get('bob').used, 0);
  });

  it('an upload that does not fit is refused at start with 507', () => {
    const { drive } = makeDrive({ quota: new QuotaService({ defaultLimit: 10 }) });
    const ns = drive.ensureUser('ana');
    assert.throws(() => drive.startUpload('ana', { ns, parentId: ROOT, name: 'big', blocks: describeBlocks([Buffer.alloc(11, 1)]) }), { status: 507 });
    assert.equal(drive.openUploads(), 0);
  });

  it('an unchanged save charges nothing', () => {
    const { drive } = makeDrive();
    const ns = drive.ensureUser('ana');
    const f = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, [Buffer.from('same')]).result.file;
    const r = uploadNow(drive, 'ana', { ns, fileId: f.id, baseVersion: 1 }, [Buffer.from('same')]).result;
    assert.equal(r.status, 'unchanged');
    assert.deepEqual(drive.quota.get('ana'), { ...drive.quota.get('ana'), used: 4, reserved: 0 });
  });

  it('purge (owner only) and the retention sweep give bytes back', () => {
    const day = 86_400_000;
    const { drive, clock } = makeDrive({ retention: { maxVersions: 1, versionMs: 30 * day, trashMs: 30 * day } });
    const ns = drive.ensureUser('ana');
    drive.share('ana', ns, ROOT, 'bob', 'editor');
    const f = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, [Buffer.from('v1')]).result.file;
    uploadNow(drive, 'ana', { ns, fileId: f.id, baseVersion: 1 }, [Buffer.from('v2!')]);
    assert.equal(drive.quota.get('ana').used, 5);
    assert.equal(drive.sweep().versionsDropped, 1);
    assert.equal(drive.quota.get('ana').used, 3);
    drive.trash('bob', ns, f.id);
    assert.throws(() => drive.purge('bob', ns, f.id), { status: 403 });
    drive.purge('ana', ns, f.id);
    assert.equal(drive.quota.get('ana').used, 0);
    clock.advance(day);
    assert.throws(() => drive.stat('ana', ns, f.id), { status: 404 });
  });
});

describe('journal reads', () => {
  it('read-your-writes: with minSeq a lagging follower is skipped', () => {
    const { drive } = makeDrive({ replication: 'manual' });
    const ns = drive.ensureUser('ana');
    const folder = drive.mkdir('ana', ns, ROOT, 'New');
    const seq = drive.cluster.get(ns).seq;
    assert.equal(drive.journal('ana', `${ns}:0`, { policy: 'any' }).entries.length, 0);
    const page = drive.journal('ana', `${ns}:0`, { minSeq: seq });
    assert.equal(page.entries[0].node.id, folder.id);
  });

  it('bad cursors are 400, unknown namespaces 404', () => {
    const { drive } = makeDrive();
    drive.ensureUser('ana');
    assert.throws(() => drive.journal('ana', 'nonsense'), { status: 400 });
    assert.throws(() => drive.journal('ana', 'u.ana:99'), { status: 400 });
    assert.throws(() => drive.journal('ana', 'u.zed:0'), { status: 404 });
  });
});
