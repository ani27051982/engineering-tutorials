/**
 * Unit tests: one namespace's versioned tree, path index, journal,
 * trash, retention and ACL inheritance (src/namespace.js).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BlockStore } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { Namespace, ROOT, nameKey, numberedName } from '../../src/namespace.js';

const DAY = 86_400_000;
const make = () => {
  const clock = new ManualClock(0);
  const blocks = new BlockStore({ clock });
  return { n: new Namespace({ id: 'u.ana', kind: 'user', owner: 'ana', clock, blocks }), clock, blocks };
};
const by = 'ana';
const put = (blocks, text) => blocks.put(Buffer.from(text)).hash;

describe('names', () => {
  it('compares names case-insensitively and in Unicode NFC', () => {
    assert.equal(nameKey('Report.PDF'), nameKey('report.pdf'));
    assert.equal(nameKey('Cafe\u0301'), nameKey('Caf\u00e9'));
  });

  it('numbers a name before its extension', () => {
    assert.equal(numberedName('plan.md', 2), 'plan (2).md');
    assert.equal(numberedName('Makefile', 1), 'Makefile (1)');
  });
});

describe('tree', () => {
  it('paths follow renames and moves of any ancestor', () => {
    const { n } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    const b = n.mkdir(a.id, 'B', { by }).node;
    const c = n.mkdir(ROOT, 'C', { by }).node;
    assert.equal(n.path(b.id), '/A/B');
    n.move(a.id, { parentId: c.id, name: 'A2', by });
    assert.equal(n.path(b.id), '/C/A2/B');
  });

  it('a rename is one journal entry and touches no blocks, however big the folder', () => {
    const { n, blocks } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    for (let i = 0; i < 100; i++) n.createFile(a.id, `f${i}`, { blocks: [put(blocks, `x${i}`)], size: 2, by });
    const before = { seq: n.seq, puts: blocks.stats().puts };
    n.move(a.id, { name: 'B', by });
    assert.equal(n.seq, before.seq + 1);
    assert.equal(blocks.stats().puts, before.puts);
  });

  it('names are unique per folder: 409, or "x (1)" with onConflict rename', () => {
    const { n } = make();
    n.mkdir(ROOT, 'Docs', { by });
    assert.throws(() => n.mkdir(ROOT, 'docs', { by }), { status: 409 });
    assert.equal(n.mkdir(ROOT, 'DOCS', { by, onConflict: 'rename' }).node.name, 'DOCS (1)');
  });

  it('refuses to move a folder into itself or its subtree', () => {
    const { n } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    const b = n.mkdir(a.id, 'B', { by }).node;
    assert.throws(() => n.move(a.id, { parentId: a.id, by }), { status: 400 });
    assert.throws(() => n.move(a.id, { parentId: b.id, by }), { status: 400 });
  });

  it('ifRev makes a rename conditional (409 when someone changed it first)', () => {
    const { n } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    n.move(a.id, { name: 'B', by, ifRev: 1 });
    assert.throws(() => n.move(a.id, { name: 'C', by, ifRev: 1 }), { status: 409 });
  });

  it('saveVersion: saved, unchanged, or a conflicted copy when the base is old', () => {
    const { n, blocks } = make();
    const f = n.createFile(ROOT, 'notes.txt', { blocks: [put(blocks, 'v1')], size: 2, by }).node;
    assert.equal(n.saveVersion(f.id, { baseVersion: 1, blocks: [put(blocks, 'v2')], size: 2, by: 'bob' }).status, 'saved');
    assert.equal(n.saveVersion(f.id, { baseVersion: 2, blocks: [put(blocks, 'v2')], size: 2, by }).status, 'unchanged');
    const r = n.saveVersion(f.id, { baseVersion: 1, blocks: [put(blocks, 'v1 ana')], size: 6, by });
    assert.equal(r.status, 'conflict');
    assert.match(r.conflictedCopy.name, /^notes \(ana's conflicted copy \d{4}-\d{2}-\d{2}\)\.txt$/);
    assert.equal(n.versions(f.id).length, 2);
  });
});

describe('journal', () => {
  it('pages entries after a cursor', () => {
    const { n } = make();
    for (let i = 0; i < 5; i++) n.mkdir(ROOT, `d${i}`, { by });
    const p1 = n.entriesSince(0, { limit: 3 });
    assert.deepEqual(p1.entries.map((e) => e.seq), [1, 2, 3]);
    assert.equal(p1.hasMore, true);
    const p2 = n.entriesSince(p1.seq, { limit: 3 });
    assert.deepEqual(p2.entries.map((e) => e.seq), [4, 5]);
    assert.equal(p2.hasMore, false);
  });

  it('a cursor older than the compacted journal gets 410; one from the future 400', () => {
    const { n } = make();
    for (let i = 0; i < 10; i++) n.mkdir(ROOT, `d${i}`, { by });
    n.compact(6);
    assert.throws(() => n.entriesSince(2), { status: 410 });
    assert.equal(n.entriesSince(5).entries[0].seq, 6);
    assert.throws(() => n.entriesSince(11), { status: 400 });
  });

  it('keeps at most journalLimit entries', () => {
    const clock = new ManualClock(0);
    const n = new Namespace({ id: 's1', kind: 'shared', owner: 'ana', clock, blocks: new BlockStore({ clock }), journalLimit: 5 });
    for (let i = 0; i < 12; i++) n.mkdir(ROOT, `d${i}`, { by });
    assert.equal(n.journal.length, 5);
    assert.throws(() => n.entriesSince(0), { status: 410 });
  });
});

describe('trash and retention', () => {
  it('a trashed folder hides its subtree and frees its name; restore renames if taken', () => {
    const { n } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    const b = n.mkdir(a.id, 'B', { by }).node;
    n.trash(a.id, { by });
    assert.equal(n.hidden(b.id), true);
    n.mkdir(ROOT, 'A', { by });
    assert.equal(n.restore(a.id, { by }).node.name, 'A (1)');
  });

  it('purge releases every block of every version', () => {
    const { n, blocks } = make();
    const f = n.createFile(ROOT, 'f', { blocks: [put(blocks, 'one')], size: 3, by }).node;
    n.saveVersion(f.id, { baseVersion: 1, blocks: [put(blocks, 'two')], size: 3, by });
    n.trash(f.id, { by });
    const r = n.purge(f.id, { by });
    assert.equal(r.bytesFreed, 6);
    assert.equal(n.bytesUsed, 0);
    assert.equal(blocks.collectGarbage(), 2);
  });

  it('sweep keeps the newest version always, drops the rest by count and age, empties old trash', () => {
    const { n, blocks, clock } = make();
    const f = n.createFile(ROOT, 'f', { blocks: [put(blocks, 'v1')], size: 2, by }).node;
    for (let v = 2; v <= 5; v++) {
      clock.advance(DAY);
      n.saveVersion(f.id, { baseVersion: v - 1, blocks: [put(blocks, `v${v}`)], size: 2, by });
    }
    assert.equal(n.sweep({ maxVersions: 3 }).versionsDropped, 2);
    assert.deepEqual(n.versions(f.id).map((v) => v.version), [3, 4, 5]);
    clock.advance(60 * DAY);
    assert.equal(n.sweep({ maxVersions: 3, versionMs: 30 * DAY }).versionsDropped, 2);
    assert.deepEqual(n.versions(f.id).map((v) => v.version), [5]);
    n.trash(f.id, { by });
    assert.equal(n.sweep({ trashMs: 30 * DAY }).trashPurged, 0);
    clock.advance(30 * DAY);
    assert.equal(n.sweep({ trashMs: 30 * DAY }).trashPurged, 1);
  });
});

describe('ACL inheritance', () => {
  it('a grant on a folder applies to its subtree; the strongest grant wins', () => {
    const { n } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    const b = n.mkdir(a.id, 'B', { by }).node;
    n.grant(a.id, 'bob', 'viewer', { by });
    n.grant(b.id, 'bob', 'editor', { by });
    assert.equal(n.roleOf('bob', a.id), 'viewer');
    assert.equal(n.roleOf('bob', b.id), 'editor');
    assert.equal(n.roleOf('ana', b.id), 'owner');
    assert.equal(n.roleOf('eve', b.id), null);
  });

  it('a link gives its role only inside its subtree, and never edit', () => {
    const { n } = make();
    const a = n.mkdir(ROOT, 'A', { by }).node;
    const other = n.mkdir(ROOT, 'Other', { by }).node;
    n.createLink(a.id, 'viewer', 'tok', { by });
    assert.equal(n.roleOf(null, a.id, 'tok'), 'viewer');
    assert.equal(n.roleOf(null, other.id, 'tok'), null);
    assert.throws(() => n.createLink(a.id, 'editor', 't2', { by }), { status: 400 });
    n.removeLink('tok', { by });
    assert.equal(n.roleOf(null, a.id, 'tok'), null);
  });

  it('members are the owner plus everyone with a grant on the root', () => {
    const { n } = make();
    n.grant(ROOT, 'bob', 'editor', { by });
    n.grant(n.mkdir(ROOT, 'A', { by }).node.id, 'cara', 'viewer', { by });
    assert.deepEqual(n.members(), ['ana', 'bob']);
  });
});
