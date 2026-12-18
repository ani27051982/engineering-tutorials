// Unit tests for the shared catalogue (no MCP).
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BOOK_ID_PATTERN, Catalogue, CatalogueError, SEED_BOOKS } from '../../shared/catalogue.js';

describe('[unit] shared catalogue', () => {
  it('searches title and author case-insensitively, in id order', () => {
    const c = new Catalogue();
    assert.deepEqual(c.search('SHELLEY').books.map((b) => b.id), ['bk-002']);
    assert.deepEqual(c.search('the').books.map((b) => b.id), ['bk-005']);
  });

  it('reports the total even when the page is cut by limit', () => {
    const r = new Catalogue().search('e', { limit: 2 });
    assert.equal(r.books.length, 2);
    assert.equal(r.total, 6);
  });

  it('filters unavailable books when asked', () => {
    assert.equal(new Catalogue().search('eliot', { availableOnly: true }).total, 0);
    assert.equal(new Catalogue().search('eliot').total, 1);
  });

  it('reserves once, then refuses with a typed error', () => {
    const c = new Catalogue();
    assert.equal(c.reserve('bk-001').available, false);
    assert.throws(() => c.reserve('bk-001'), (e: unknown) => e instanceof CatalogueError && e.code === 'ALREADY_RESERVED');
    assert.throws(() => c.reserve('bk-999'), (e: unknown) => e instanceof CatalogueError && e.code === 'NOT_FOUND');
  });

  it('never shares state between instances or leaks references', () => {
    const a = new Catalogue();
    a.reserve('bk-001');
    assert.equal(new Catalogue().get('bk-001')?.available, true);
    const copy = a.get('bk-002');
    if (copy) copy.available = false;
    assert.equal(a.get('bk-002')?.available, true);
    assert.equal(SEED_BOOKS[0]?.available, true);
  });

  it('seed ids all match the id pattern', () => {
    assert.ok(SEED_BOOKS.every((b) => BOOK_ID_PATTERN.test(b.id)));
  });
});
