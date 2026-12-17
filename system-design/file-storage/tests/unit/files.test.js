/**
 * Unit tests for files.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { StorageError, counterIds } from '../../src/errors.js';
import { FileService, conflictedCopyName, contentHash } from '../../src/files.js';

const status = (code) => (err) => err instanceof StorageError && err.status === code;
const START = Date.UTC(2026, 2, 2, 9, 0);

function setup() {
  const clock = new ManualClock(START);
  const files = new FileService({ clock, ids: counterIds('f'), maxBlockBytes: 1024 });
  /** Uploads blocks as `user` and returns {blocks, size} ready to commit. */
  const put = (user, ...texts) => {
    const blocks = texts.map((t) => files.putBlock(user, Buffer.from(t)).hash);
    return { blocks, size: texts.reduce((n, t) => n + Buffer.byteLength(t), 0) };
  };
  return { files, clock, put };
}

describe('conflictedCopyName', () => {
  it('puts the user and date before the extension', () => {
    assert.equal(conflictedCopyName('report.txt', 'bob', START), "report (bob's conflicted copy 2026-03-02).txt");
    assert.equal(conflictedCopyName('Makefile', 'bob', START), "Makefile (bob's conflicted copy 2026-03-02)");
    assert.equal(conflictedCopyName('.bashrc', 'bob', START), ".bashrc (bob's conflicted copy 2026-03-02)");
    assert.equal(conflictedCopyName('a.tar.gz', 'bob', START), "a.tar (bob's conflicted copy 2026-03-02).gz");
  });
});

describe('contentHash', () => {
  it('depends on the blocks and their order', () => {
    const [a, b] = [sha256(Buffer.from('a')), sha256(Buffer.from('b'))];
    assert.equal(contentHash([a, b]), contentHash([a, b]));
    assert.notEqual(contentHash([a, b]), contentHash([b, a]));
  });
});

describe('FileService: blocks', () => {
  it('rejects empty, oversized and badly named blocks', () => {
    const { files } = setup();
    assert.throws(() => files.putBlock('ana', Buffer.alloc(0)), status(400));
    assert.throws(() => files.putBlock('ana', Buffer.alloc(1025)), status(413));
    assert.throws(() => files.putBlock('ana', Buffer.from('x'), 'ABC'), status(400));
    assert.throws(() => files.putBlock('bad user', Buffer.from('x')), status(400));
  });

  it('reports missing blocks per user, without duplicates', () => {
    const { files, put } = setup();
    const { blocks } = put('ana', 'one');
    const two = sha256(Buffer.from('two'));
    assert.deepEqual(files.missingBlocks('ana', [blocks[0], two, two]), [two]);
    // bob never uploaded "one" and cannot read any file with it.
    assert.deepEqual(files.missingBlocks('bob', [blocks[0]]), [blocks[0]]);
    assert.throws(() => files.missingBlocks('ana', 'nope'), status(400));
    assert.throws(() => files.missingBlocks('ana', ['xyz']), status(400));
  });

  it('lets a reader of a file use its blocks', () => {
    const { files, put } = setup();
    const f = files.create('ana', { name: 'a.txt', ...put('ana', 'one') });
    assert.throws(() => files.readBlock('bob', f.blocks[0]), status(404));
    files.share('ana', f.id, 'bob', 'viewer');
    assert.equal(files.readBlock('bob', f.blocks[0]).toString(), 'one');
    assert.deepEqual(files.missingBlocks('bob', f.blocks), []);
  });
});

describe('FileService: files and versions', () => {
  it('creates a file with version 1', () => {
    const { files, put } = setup();
    const f = files.create('ana', { name: 'notes.txt', ...put('ana', 'hello ', 'world') });
    assert.equal(f.id, 'f1');
    assert.deepEqual([f.version, f.latestVersion, f.size, f.role, f.owner], [1, 1, 11, 'owner', 'ana']);
    assert.equal(f.createdAt, '2026-03-02T09:00:00.000Z');
    assert.equal(files.read('ana', f.id).toString(), 'hello world');
  });

  it('allows an empty file', () => {
    const { files } = setup();
    const f = files.create('ana', { name: 'empty', blocks: [], size: 0 });
    assert.equal(files.read('ana', f.id).length, 0);
  });

  it('validates names, block lists and sizes', () => {
    const { files, put } = setup();
    const c = put('ana', 'abc');
    for (const name of ['', '   ', 'a/b', 'a\\b', 'x'.repeat(256), 42]) {
      assert.throws(() => files.create('ana', { name, ...c }), status(400), String(name));
    }
    assert.throws(() => files.create('ana', { name: 'a', blocks: c.blocks, size: 4 }), status(400));
    assert.throws(() => files.create('ana', { name: 'a', blocks: ['nothex'], size: 3 }), status(400));
    assert.throws(() => files.create('ana', { name: 'a', blocks: [sha256(Buffer.from('never uploaded'))], size: 14 }), /upload these blocks first/);
  });

  it('saves versions, keeps history and reads any version', () => {
    const { files, put, clock } = setup();
    const f = files.create('ana', { name: 'a.txt', ...put('ana', 'v1') });
    clock.advance(1000);
    const r = files.commit('ana', f.id, { baseVersion: 1, ...put('ana', 'v2!') });
    assert.equal(r.status, 'saved');
    assert.equal(r.file.version, 2);
    assert.equal(files.read('ana', f.id, 1).toString(), 'v1');
    assert.equal(files.read('ana', f.id).toString(), 'v2!');
    assert.deepEqual(files.versions('ana', f.id).map((v) => [v.version, v.size, v.basedOn, v.createdAt]), [
      [1, 2, 0, '2026-03-02T09:00:00.000Z'], [2, 3, 1, '2026-03-02T09:00:01.000Z']]);
    assert.throws(() => files.describe('ana', f.id, 3), status(404));
    assert.throws(() => files.describe('ana', f.id, 0), status(404));
  });

  it('treats a save of identical bytes as unchanged', () => {
    const { files, put } = setup();
    const c = put('ana', 'same');
    const f = files.create('ana', { name: 'a', ...c });
    assert.equal(files.commit('ana', f.id, { baseVersion: 1, ...c }).status, 'unchanged');
    assert.equal(files.describe('ana', f.id).latestVersion, 1);
  });

  it('rejects a baseVersion outside the history', () => {
    const { files, put } = setup();
    const c = put('ana', 'x');
    const f = files.create('ana', { name: 'a', ...c });
    for (const baseVersion of [0, 2, '1', undefined]) {
      assert.throws(() => files.commit('ana', f.id, { baseVersion, ...c }), status(400));
    }
  });
});

describe('FileService: conflicts', () => {
  it('keeps the newer version and stores a stale save as a conflicted copy', () => {
    const { files, put } = setup();
    const f = files.create('ana', { name: 'plan.md', ...put('ana', 'base') });
    files.share('ana', f.id, 'bob', 'editor');
    files.share('ana', f.id, 'cara', 'viewer');
    files.commit('ana', f.id, { baseVersion: 1, ...put('ana', 'ana edit') });
    const r = files.commit('bob', f.id, { baseVersion: 1, ...put('bob', 'bob edit') });
    assert.equal(r.status, 'conflict');
    assert.equal(r.file.version, 2);
    assert.equal(files.read('ana', f.id).toString(), 'ana edit');
    assert.equal(r.conflictedCopy.name, "plan (bob's conflicted copy 2026-03-02).md");
    assert.equal(r.conflictedCopy.conflictOf, f.id);
    assert.equal(r.conflictedCopy.owner, 'ana');
    assert.equal(files.read('bob', r.conflictedCopy.id).toString(), 'bob edit');
    // Everyone who can see the original can see the copy.
    assert.deepEqual(files.access('ana', r.conflictedCopy.id).map((a) => `${a.user}:${a.role}`), ['ana:owner', 'bob:editor', 'cara:viewer']);
  });

  it('does not conflict when a stale save has the same bytes as the head', () => {
    const { files, put } = setup();
    const f = files.create('ana', { name: 'a', ...put('ana', 'base') });
    files.share('ana', f.id, 'bob', 'editor');
    const edit = put('ana', 'same edit');
    files.commit('ana', f.id, { baseVersion: 1, ...edit });
    put('bob', 'same edit');
    assert.equal(files.commit('bob', f.id, { baseVersion: 1, ...edit }).status, 'unchanged');
    assert.equal(files.list('ana').length, 1);
  });
});

describe('FileService: sharing', () => {
  it('enforces viewer and editor permissions', () => {
    const { files, put } = setup();
    const f = files.create('ana', { name: 'a', ...put('ana', 'x') });
    files.share('ana', f.id, 'bob', 'editor');
    files.share('ana', f.id, 'cara', 'viewer');
    assert.equal(files.describe('cara', f.id).role, 'viewer');
    assert.throws(() => files.commit('cara', f.id, { baseVersion: 1, ...put('cara', 'y') }), status(403));
    assert.equal(files.commit('bob', f.id, { baseVersion: 1, ...put('bob', 'y') }).status, 'saved');
    assert.throws(() => files.share('bob', f.id, 'dan', 'viewer'), status(403));
    assert.throws(() => files.describe('eve', f.id), status(404));
  });

  it('changes and revokes roles; only valid roles and users', () => {
    const { files, put } = setup();
    const f = files.create('ana', { name: 'a', ...put('ana', 'x') });
    files.share('ana', f.id, 'bob', 'viewer');
    assert.deepEqual(files.share('ana', f.id, 'bob', 'editor'), [{ user: 'ana', role: 'owner' }, { user: 'bob', role: 'editor' }]);
    assert.throws(() => files.share('ana', f.id, 'bob', 'admin'), status(400));
    assert.throws(() => files.share('ana', f.id, 'ana', 'viewer'), status(400));
    assert.throws(() => files.share('ana', f.id, 'no spaces', 'viewer'), status(400));
    assert.deepEqual(files.unshare('ana', f.id, 'bob'), [{ user: 'ana', role: 'owner' }]);
    assert.throws(() => files.unshare('ana', f.id, 'bob'), status(404));
    assert.throws(() => files.describe('bob', f.id), status(404));
  });

  it('lists only files the user can read', () => {
    const { files, put } = setup();
    files.create('ana', { name: 'mine', ...put('ana', 'a') });
    const shared = files.create('ana', { name: 'shared', ...put('ana', 'b') });
    files.create('bob', { name: 'bobs', ...put('bob', 'c') });
    files.share('ana', shared.id, 'bob', 'viewer');
    assert.deepEqual(files.list('bob').map((f) => `${f.name}:${f.role}`), ['shared:viewer', 'bobs:owner']);
  });
});
