// Unit tests: behavioral/iterator
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  ForwardIterator, ReverseIterator, FilterIterator, Playlist, PagedSongApi, PaginatedIterator, IteratorExhaustedError,
} from '../../behavioral/iterator/playlist.js';

function makePlaylist() {
  const p = new Playlist();
  p.add('Blue Train', 'jazz');
  p.add('Paranoid', 'rock');
  p.add('So What', 'jazz');
  return p;
}

const titles = (it) => [...it].map((s) => s.title);
const songs = (n) => Array.from({ length: n }, (_, i) => ({ title: `T${i}`, genre: 'pop' }));

test('forward and reverse orders', () => {
  assert.deepEqual(titles(makePlaylist().iterator()), ['Blue Train', 'Paranoid', 'So What']);
  assert.deepEqual(titles(makePlaylist().reverseIterator()), ['So What', 'Paranoid', 'Blue Train']);
});

test('next on an exhausted iterator throws and stays exhausted', () => {
  const it = new ForwardIterator([1]);
  assert.equal(it.next(), 1);
  assert.throws(() => it.next(), IteratorExhaustedError);
  assert.throws(() => it.next(), IteratorExhaustedError);
  assert.equal(it.hasNext(), false);
});

test('empty collections', () => {
  for (const it of [new ForwardIterator([]), new ReverseIterator([]), new Playlist().genreIterator('jazz')]) {
    assert.equal(it.hasNext(), false);
    assert.throws(() => it.next(), IteratorExhaustedError);
  }
});

test('hasNext is idempotent on the filter iterator', () => {
  const it = makePlaylist().genreIterator('jazz');
  for (let i = 0; i < 5; i += 1) assert.equal(it.hasNext(), true);
  assert.equal(it.next().title, 'Blue Train');
  assert.equal(it.hasNext() && it.hasNext(), true);
  assert.equal(it.next().title, 'So What');
  assert.equal(it.hasNext(), false);
});

test('a genre with no match is empty', () => {
  const it = makePlaylist().genreIterator('blues');
  assert.equal(it.hasNext(), false);
  assert.throws(() => it.next(), IteratorExhaustedError);
});

test('the filter wraps any iterator', () => {
  const evens = new FilterIterator(new ReverseIterator([1, 2, 3, 4, 5, 6]), (n) => n % 2 === 0);
  assert.deepEqual([...evens], [6, 4, 2]);
});

test('an iterator works on a snapshot of the playlist', () => {
  const p = makePlaylist();
  const it = p.iterator();
  p.add('Late addition', 'pop');
  assert.deepEqual(titles(it), ['Blue Train', 'Paranoid', 'So What']);
  assert.equal(p.size(), 4);
});

test('songs are frozen and the playlist supports for...of', () => {
  const p = makePlaylist();
  assert.throws(() => { p.add('x', 'y').title = 'changed'; }, TypeError);
  assert.deepEqual([...p].map((s) => s.title), ['Blue Train', 'Paranoid', 'So What', 'x']);
});

test('paged API pages and counts', () => {
  const api = new PagedSongApi(songs(5), 2);
  const page = api.fetchPage(2);
  assert.deepEqual(page.items.map((s) => s.title), ['T4']);
  assert.equal(page.hasMore, false);
  assert.equal(api.fetchPage(0).hasMore, true);
  assert.equal(api.fetchCount(), 2);
});

test('paged API rejects a page size below one', () => {
  assert.throws(() => new PagedSongApi([], 0), RangeError);
  assert.throws(() => new PagedSongApi([], 1.5), RangeError);
});

test('the paginated iterator is lazy', () => {
  const api = new PagedSongApi(songs(5), 2);
  const it = new PaginatedIterator(api);
  assert.equal(api.fetchCount(), 0, 'constructor must not fetch');
  assert.equal(it.next().title, 'T0');
  assert.equal(it.next().title, 'T1');
  assert.equal(api.fetchCount(), 1);
  assert.equal(it.hasNext(), true);
  assert.equal(api.fetchCount(), 2);
  assert.deepEqual(titles(it), ['T2', 'T3', 'T4']);
  assert.equal(api.fetchCount(), 3);
  assert.throws(() => it.next(), IteratorExhaustedError);
  assert.equal(api.fetchCount(), 3, 'no fetch after a page said hasMore=false');
});

test('the paginated iterator fetches once for an empty API', () => {
  const api = new PagedSongApi([], 3);
  const it = new PaginatedIterator(api);
  assert.equal(it.hasNext(), false);
  assert.equal(it.hasNext(), false);
  assert.equal(api.fetchCount(), 1);
});

test('the paginated iterator skips an empty page that still says hasMore', () => {
  class GappyApi extends PagedSongApi {
    fetchPage(index) {
      const page = super.fetchPage(index);
      return index === 0 ? { items: [], hasMore: true } : page;
    }
  }
  assert.deepEqual(titles(new PaginatedIterator(new GappyApi(songs(3), 2))), ['T2']);
});

test('a page whose fetch failed is fetched again, not skipped', () => {
  let calls = 0;
  class FlakyApi extends PagedSongApi {
    fetchPage(index) {
      calls += 1;
      if (calls === 1) throw new Error('connection reset');
      return super.fetchPage(index);
    }
  }
  const it = new PaginatedIterator(new FlakyApi(songs(3), 2));
  assert.throws(() => it.hasNext(), /connection reset/);
  assert.deepEqual(titles(it), ['T0', 'T1', 'T2']);
});
