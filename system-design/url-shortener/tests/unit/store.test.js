/**
 * Unit tests for store.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { CachedStore, DuplicateKeyError, SlowStore } from '../../src/store.js';

describe('SlowStore', () => {
  it('counts reads and writes and rejects duplicate inserts', async () => {
    const db = new SlowStore();
    await db.insert({ code: 'a', url: 'https://a.example' });
    await assert.rejects(db.insert({ code: 'a', url: 'https://b.example' }), DuplicateKeyError);
    assert.deepEqual(await db.get('a'), { code: 'a', url: 'https://a.example' });
    assert.equal(await db.get('zz'), null);
    assert.equal(db.reads, 2);
    assert.equal(db.writes, 2);
  });

  it('returns copies so callers cannot mutate stored rows', async () => {
    const db = new SlowStore();
    await db.insert({ code: 'a', url: 'x' });
    (await db.get('a')).url = 'changed';
    assert.equal((await db.get('a')).url, 'x');
  });

  it('honours artificial latency', async () => {
    const db = new SlowStore({ latencyMs: 15 });
    const start = performance.now();
    await db.get('a');
    assert.ok(performance.now() - start >= 10);
  });

  it('update reports missing rows', async () => {
    const db = new SlowStore();
    assert.equal(await db.update('nope', { url: 'x' }), false);
  });
});

describe('CachedStore (cache-aside)', () => {
  it('serves repeat reads from the cache', async () => {
    const db = new SlowStore();
    await db.insert({ code: 'a', url: 'https://a.example' });
    const store = new CachedStore(db, { capacity: 10 });
    for (let i = 0; i < 5; i++) assert.equal((await store.get('a')).url, 'https://a.example');
    assert.equal(db.reads, 1);
    assert.deepEqual(store.stats(), { hits: 4, misses: 1, hitRatio: 0.8, size: 1, evictions: 0 });
  });

  it('does not cache misses', async () => {
    const db = new SlowStore();
    const store = new CachedStore(db);
    assert.equal(await store.get('later'), null);
    await store.insert({ code: 'later', url: 'https://l.example' });
    assert.equal((await store.get('later')).url, 'https://l.example');
  });

  it('does not populate the cache on insert', async () => {
    const store = new CachedStore(new SlowStore());
    await store.insert({ code: 'a', url: 'x' });
    assert.equal(store.stats().size, 0);
  });

  it('invalidates on update', async () => {
    const db = new SlowStore();
    const store = new CachedStore(db);
    await store.insert({ code: 'a', url: 'old' });
    await store.get('a');
    assert.ok(await store.update('a', { url: 'new' }));
    assert.equal((await store.get('a')).url, 'new');
  });

  it('evicts cold entries when full', async () => {
    const db = new SlowStore();
    const store = new CachedStore(db, { capacity: 2 });
    for (const code of ['a', 'b', 'c']) await store.insert({ code, url: code });
    for (const code of ['a', 'b', 'c']) await store.get(code);
    assert.equal(store.stats().evictions, 1);
    await store.get('a'); // was evicted: miss again
    assert.equal(store.stats().misses, 4);
  });

  it('reports a zero hit ratio before any read', () => {
    assert.equal(new CachedStore(new SlowStore()).stats().hitRatio, 0);
  });
});
