/**
 * Unit tests for blockstore.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BlockStore, HASH_PATTERN, sha256 } from '../../src/blockstore.js';
import { StorageError } from '../../src/errors.js';

const status = (code) => (err) => err instanceof StorageError && err.status === code;

describe('sha256', () => {
  it('is the standard hex digest', () => {
    assert.equal(sha256(Buffer.from('abc')), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
    assert.match(sha256(Buffer.alloc(0)), HASH_PATTERN);
  });
});

describe('BlockStore', () => {
  it('stores identical content once and counts the duplicate upload', () => {
    const s = new BlockStore();
    const a = s.put(Buffer.from('hello'));
    const b = s.put(Buffer.from('hello'));
    assert.deepEqual([a.created, b.created], [true, false]);
    assert.equal(a.hash, b.hash);
    assert.deepEqual(s.stats(), { blocks: 1, storedBytes: 5, puts: 2, duplicatePuts: 1, bytesReceived: 10 });
  });

  it('recomputes the hash and rejects a mismatching claim', () => {
    const s = new BlockStore();
    assert.throws(() => s.put(Buffer.from('evil'), sha256(Buffer.from('good'))), status(400));
    assert.equal(s.stats().blocks, 0);
    assert.equal(s.put(Buffer.from('good'), sha256(Buffer.from('good'))).created, true);
  });

  it('copies the bytes so the caller can reuse its buffer', () => {
    const s = new BlockStore();
    const buf = Buffer.from('abcd');
    const { hash } = s.put(buf);
    buf.fill(0);
    assert.equal(s.get(hash).toString(), 'abcd');
  });

  it('reference-counts and collects only unreferenced blocks', () => {
    const s = new BlockStore();
    const kept = s.put(Buffer.from('kept')).hash;
    const dropped = s.put(Buffer.from('dropped')).hash;
    assert.equal(s.retain(kept), 1);
    assert.equal(s.retain(kept), 2);
    assert.equal(s.release(kept), 1);
    assert.equal(s.collectGarbage(), 1);
    assert.equal(s.has(dropped), false);
    assert.equal(s.has(kept), true);
    assert.equal(s.refs(kept), 1);
  });

  it('refuses to reference unknown blocks or over-release', () => {
    const s = new BlockStore();
    assert.throws(() => s.retain('0'.repeat(64)), status(400));
    assert.throws(() => s.size('0'.repeat(64)), status(400));
    const { hash } = s.put(Buffer.from('x'));
    assert.throws(() => s.release(hash), /unreferenced/);
    assert.equal(s.get('f'.repeat(64)), null);
    assert.equal(s.refs('f'.repeat(64)), 0);
  });
});
