// Regression: fixtures/regression/iterator.json (expected[i] = result of ops[i])
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import {
  Playlist, PagedSongApi, PaginatedIterator, IteratorExhaustedError,
} from '../../behavioral/iterator/playlist.js';

/** Builds the iterator a case names; `api` is set for the paged kind only. */
function build(c) {
  const playlist = new Playlist();
  for (const s of c.songs) playlist.add(s.title, s.genre);
  const spec = c.iterator;
  switch (spec.kind) {
    case 'forward': return { it: playlist.iterator() };
    case 'reverse': return { it: playlist.reverseIterator() };
    case 'genre': return { it: playlist.genreIterator(spec.genre) };
    case 'paged': {
      const api = new PagedSongApi([...playlist], spec.page_size);
      return { it: new PaginatedIterator(api), api };
    }
    default: throw new Error(`unknown kind ${spec.kind}`);
  }
}

for (const c of loadFixture('iterator').cases) {
  test(`iterator: ${c.name}`, () => {
    const { it, api } = build(c);
    const actual = c.ops.map(([op]) => {
      switch (op) {
        case 'has_next': return it.hasNext();
        case 'next':
          try {
            return it.next().title;
          } catch (err) {
            if (!(err instanceof IteratorExhaustedError)) throw err;
            return ERROR;
          }
        case 'drain': {
          const rest = [];
          while (it.hasNext()) rest.push(it.next().title);
          return rest;
        }
        case 'fetches': return api.fetchCount();
        default: throw new Error(`unknown op ${op}`);
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
