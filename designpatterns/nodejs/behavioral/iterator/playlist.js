/**
 * Iterator pattern: walk a collection without knowing how it is stored.
 *
 * - `ForwardIterator` / `ReverseIterator` walk any array.
 * - `FilterIterator` wraps another iterator and yields only matches.
 * - `Playlist` (the aggregate) hands out iterators instead of its array.
 * - `PaginatedIterator` walks a fake paged API (`PagedSongApi`), fetching
 *   a page only when it needs the next song.
 *
 * Every iterator has `hasNext()` (never advances) and `next()` (throws
 * `IteratorExhaustedError` at the end). JavaScript's own protocol uses
 * `next() -> {value, done}`, so the classes also implement
 * `[Symbol.iterator]()` for `for...of` and spreading.
 *
 * Behaviour matches `fixtures/regression/iterator.json`.
 *
 * @module behavioral/iterator/playlist
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown by `next()` when no element is left. */
export class IteratorExhaustedError extends Error {
  /** @param {string} what which iterator */
  constructor(what) {
    super(`${what} is exhausted`);
    this.name = 'IteratorExhaustedError';
  }
}

/**
 * The iterator interface every class here implements.
 * @template T
 * @typedef {object} CollectionIterator
 * @property {() => boolean} hasNext whether `next()` would return an element; never advances
 * @property {() => T} next returns the next element and advances
 */

/**
 * Shared adapter to the JavaScript iteration protocol.
 * @template T
 */
class IteratorBase {
  /** @returns {boolean} */
  hasNext() {
    throw new Error('hasNext() is abstract');
  }

  /** @returns {T} */
  next() {
    throw new Error('next() is abstract');
  }

  /**
   * Lets `for (const x of it)` and `[...it]` consume the remaining elements.
   * @returns {Generator<T>}
   */
  *[Symbol.iterator]() {
    while (this.hasNext()) {
      yield this.next();
    }
  }
}

/**
 * Walks an array from first to last element.
 * @template T
 * @extends {IteratorBase<T>}
 */
export class ForwardIterator extends IteratorBase {
  #items;
  #pos = 0;

  /** @param {readonly T[]} items copied, so later changes to the array do not leak in */
  constructor(items) {
    super();
    this.#items = [...items];
  }

  /** @returns {boolean} */
  hasNext() {
    return this.#pos < this.#items.length;
  }

  /** @returns {T} */
  next() {
    if (!this.hasNext()) throw new IteratorExhaustedError('forward iterator');
    return this.#items[this.#pos++];
  }
}

/**
 * Walks an array from last to first element.
 * @template T
 * @extends {IteratorBase<T>}
 */
export class ReverseIterator extends IteratorBase {
  #items;
  #pos;

  /** @param {readonly T[]} items copied */
  constructor(items) {
    super();
    this.#items = [...items];
    // Index of the next element to return; -1 means exhausted. Starting at
    // length - 1 (not length) is the off-by-one to get right.
    this.#pos = this.#items.length - 1;
  }

  /** @returns {boolean} */
  hasNext() {
    return this.#pos >= 0;
  }

  /** @returns {T} */
  next() {
    if (!this.hasNext()) throw new IteratorExhaustedError('reverse iterator');
    return this.#items[this.#pos--];
  }
}

const EMPTY = Symbol('empty');

/**
 * Yields only the elements of `source` for which `predicate` is true.
 *
 * To answer `hasNext()` it must find the next match, so it pulls from the
 * source and keeps that one element buffered until `next()` returns it.
 * Without the buffer, `hasNext()` would swallow a match.
 * @template T
 * @extends {IteratorBase<T>}
 */
export class FilterIterator extends IteratorBase {
  #source;
  #predicate;
  /** @type {T | typeof EMPTY} */
  #buffered = EMPTY;

  /**
   * @param {CollectionIterator<T>} source any iterator with hasNext/next
   * @param {(item: T) => boolean} predicate which elements pass
   */
  constructor(source, predicate) {
    super();
    this.#source = source;
    this.#predicate = predicate;
  }

  /** @returns {boolean} */
  hasNext() {
    while (this.#buffered === EMPTY && this.#source.hasNext()) {
      const candidate = this.#source.next();
      if (this.#predicate(candidate)) this.#buffered = candidate;
    }
    return this.#buffered !== EMPTY;
  }

  /** @returns {T} */
  next() {
    if (!this.hasNext()) throw new IteratorExhaustedError('filter iterator');
    const item = /** @type {T} */ (this.#buffered);
    this.#buffered = EMPTY;
    return item;
  }
}

/**
 * One playlist entry.
 * @typedef {Readonly<{title: string, genre: string}>} Song
 */

/** The aggregate: owns songs and creates iterators over them. */
export class Playlist {
  /** @type {Song[]} */
  #songs = [];

  /**
   * Appends a song.
   * @param {string} title
   * @param {string} genre
   * @returns {Song} the frozen song
   */
  add(title, genre) {
    const song = Object.freeze({ title, genre });
    this.#songs.push(song);
    return song;
  }

  /** @returns {number} number of songs */
  size() {
    return this.#songs.length;
  }

  /** @returns {ForwardIterator<Song>} insertion order, over a snapshot */
  iterator() {
    return new ForwardIterator(this.#songs);
  }

  /** @returns {ReverseIterator<Song>} last song first */
  reverseIterator() {
    return new ReverseIterator(this.#songs);
  }

  /**
   * @param {string} genre
   * @returns {FilterIterator<Song>} songs of one genre, insertion order
   */
  genreIterator(genre) {
    return new FilterIterator(this.iterator(), (song) => song.genre === genre);
  }

  /** @returns {ForwardIterator<Song>} so `for (const s of playlist)` works */
  [Symbol.iterator]() {
    return this.iterator()[Symbol.iterator]();
  }
}

/**
 * One page returned by the paged API.
 * @typedef {Readonly<{items: readonly Song[], hasMore: boolean}>} SongPage
 */

/**
 * A fake paged web API: `fetchPage(i)` returns songs `[i*k, (i+1)*k)`.
 * `fetchCount()` counts calls, which is how tests prove laziness.
 */
export class PagedSongApi {
  #songs;
  #fetches = 0;

  /**
   * @param {readonly Song[]} songs
   * @param {number} pageSize at least 1
   * @throws {RangeError} if pageSize is not a whole number >= 1
   */
  constructor(songs, pageSize) {
    if (!Number.isInteger(pageSize) || pageSize < 1) {
      throw new RangeError(`pageSize must be a whole number >= 1: ${pageSize}`);
    }
    this.#songs = [...songs];
    this.pageSize = pageSize;
  }

  /**
   * Returns one page; every call counts as a network round trip.
   * @param {number} index 0-based page number
   * @returns {SongPage}
   */
  fetchPage(index) {
    this.#fetches += 1;
    const start = index * this.pageSize;
    const end = start + this.pageSize;
    return Object.freeze({ items: Object.freeze(this.#songs.slice(start, end)), hasMore: end < this.#songs.length });
  }

  /** @returns {number} pages fetched so far */
  fetchCount() {
    return this.#fetches;
  }
}

/**
 * Walks every song of a `PagedSongApi`, one page at a time. Nothing is
 * fetched in the constructor; a page is fetched only when a song that is not
 * loaded yet is needed, and never after a page said `hasMore: false`.
 * @extends {IteratorBase<Song>}
 */
export class PaginatedIterator extends IteratorBase {
  #api;
  /** @type {readonly Song[]} */
  #page = [];
  #posInPage = 0;
  #nextPage = 0;
  #hasMore = true;

  /** @param {PagedSongApi} api */
  constructor(api) {
    super();
    this.#api = api;
  }

  #ensureLoaded() {
    // `while`, not `if`: an empty page that still says hasMore must not end the walk.
    while (this.#posInPage >= this.#page.length && this.#hasMore) {
      const page = this.#api.fetchPage(this.#nextPage);
      this.#nextPage += 1; // only now: if fetchPage throws, the next call asks for the same page again
      this.#page = page.items;
      this.#posInPage = 0;
      this.#hasMore = page.hasMore;
    }
  }

  /** @returns {boolean} */
  hasNext() {
    this.#ensureLoaded();
    return this.#posInPage < this.#page.length;
  }

  /** @returns {Song} */
  next() {
    if (!this.hasNext()) throw new IteratorExhaustedError('paginated iterator');
    return this.#page[this.#posInPage++];
  }
}

/**
 * Runnable demo: walks one playlist forwards, backwards and filtered by
 * genre without exposing its internal array, uses `for...of` through
 * `Symbol.iterator`, then walks a paged API lazily and counts how many
 * pages it had to fetch. Ends with the exhausted-iterator error and an
 * invalid page size.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/iterator/playlist.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Iterator: playlist and paged API ==');
  const playlist = new Playlist();
  playlist.add('Blue Train', 'jazz');
  playlist.add('Paranoid', 'rock');
  playlist.add('So What', 'jazz');
  playlist.add('Black Dog', 'rock');
  playlist.add('Take Five', 'jazz');
  const drain = (iterator) => {
    const titles = [];
    while (iterator.hasNext()) titles.push(iterator.next().title);
    return titles.join(', ');
  };
  console.log(`iterator() -> ${drain(playlist.iterator())}`);
  console.log(`reverseIterator() -> ${drain(playlist.reverseIterator())}`);
  console.log(`genreIterator('jazz') -> ${drain(playlist.genreIterator('jazz'))}`);
  console.log(`genreIterator('pop') (no match) -> [${drain(playlist.genreIterator('pop'))}]`);
  console.log(`for...of -> ${[...playlist].map((song) => song.genre).join(', ')}`);
  const api = new PagedSongApi([...playlist], 2);
  const paged = new PaginatedIterator(api);
  // Pages load lazily: reading the first song fetches only page 0.
  const first = paged.next();
  console.log(`PaginatedIterator first next() -> ${first.title} (pages fetched ${api.fetchCount()})`);
  const rest = [];
  while (paged.hasNext()) rest.push(paged.next().title);
  console.log(`rest -> ${rest.join(', ')} (pages fetched ${api.fetchCount()} for ${playlist.size()} songs)`);
  try {
    paged.next();
  } catch (err) {
    console.log(`next() after the end -> error: ${err.name}: ${err.message}`);
  }
  try {
    new PagedSongApi([], 0);
  } catch (err) {
    console.log(`new PagedSongApi([], 0) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
