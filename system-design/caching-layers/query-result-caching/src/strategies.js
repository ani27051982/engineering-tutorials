/**
 * Five ways to decide which cached results a write makes wrong.
 *
 *   ttl      do nothing, wait for the entry to expire
 *   rows     tag each result with the ids of the rows it read
 *   ranges   tag each result with its predicate and page boundary
 *   groups   put a counter per category in the cache key
 *   inplace  like ranges, but change the cached answer instead of dropping it
 *
 * The cache (`query-cache.js`) is the same for all of them and calls:
 *
 *   keyOf(q)                the cache key, asked before the database read
 *   fetchLimit(q)           how many rows to ask the database for
 *   add(entry)              a new entry: index it
 *   remove(entry)           the entry is gone or already stale: forget it
 *   affected(change)        the entries this change can alter
 *   touches(entry, change)  the same question for one entry (store check)
 *   update(entry, change)   try to repair the entry; false means drop it
 *   missesChanges           true when a change can alter an entry that
 *                           `affected` does not name, so "applied" does not
 *                           prove that a fresh entry contains it
 *
 * `stats` counts the matching work: index nodes read, entries tested.
 * @module strategies
 *
 * @author Animesh Kumar Dubey
 */

import { affects } from './footprint.js';
import { ANY, comparePosition, matches, visible } from './query.js';
import { NODES_PER_STAB, RangeIndex } from './range-index.js';

/** TTL only: writes are invisible to the cache. Also the base of the others. */
export class TtlOnly {
  constructor() {
    this.name = 'ttl';
    this.missesChanges = true;
    this.stats = { nodesRead: 0, entriesTested: 0, tags: 0 };
  }

  /** @returns {string} the cache key of a query, fixed before the database read */
  keyOf(q) {
    return q.key;
  }

  /** @returns {number} how many rows to ask the database for */
  fetchLimit(q) {
    return q.limit;
  }

  /** Indexes a new entry. */
  add() {}

  /** Forgets an entry. */
  remove() {}

  /** @returns {object[]} the entries a change can alter */
  affected() {
    return [];
  }

  /** @returns {boolean} whether a change can alter this one entry */
  touches() {
    return false;
  }

  /** @returns {boolean} true when the entry was repaired and is right again */
  update() {
    return false;
  }
}

/**
 * Row tags: id -> entries that read that row. It catches every change to a
 * row the result has seen and none to a row it has not (worked example 2).
 */
export class RowTags extends TtlOnly {
  constructor() {
    super();
    this.name = 'rows';
    this.byRow = new Map();
  }

  add(entry) {
    for (const id of entry.ids) {
      if (!this.byRow.has(id)) this.byRow.set(id, new Set());
      this.byRow.get(id).add(entry);
    }
    this.stats.tags += entry.ids.length;
  }

  remove(entry) {
    for (const id of entry.ids) {
      const entries = this.byRow.get(id);
      entries.delete(entry);
      if (entries.size === 0) this.byRow.delete(id);
    }
    this.stats.tags -= entry.ids.length;
  }

  affected(change) {
    const entries = [...(this.byRow.get(change.id) ?? [])];
    this.stats.nodesRead++;
    this.stats.entriesTested += entries.length;
    return entries;
  }

  touches(entry, change) {
    return entry.ids.includes(change.id);
  }
}

/**
 * Range tags: the footprint of each result, found through one RangeIndex per
 * category (and one for queries without a category). `matcher: 'scan'` tests
 * every cached entry instead; it gives the same answers and exists to show
 * the cost.
 */
export class RangeTags extends TtlOnly {
  /** @param {{matcher?: 'index'|'scan'}} [o] */
  constructor({ matcher = 'index' } = {}) {
    super();
    this.name = 'ranges';
    this.missesChanges = false;
    this.matcher = matcher;
    this.groups = new Map(); // category or ANY -> RangeIndex
    this.entries = new Set();
  }

  add(entry) {
    const group = entry.query.category ?? ANY;
    if (!this.groups.has(group)) this.groups.set(group, new RangeIndex());
    // The footprint may shrink later (in-place updates), so remember what was indexed.
    entry.indexed = { group, lo: entry.footprint.lo, hi: entry.footprint.hi };
    this.groups.get(group).add(entry.indexed.lo, entry.indexed.hi, entry);
    this.entries.add(entry);
    this.stats.tags++;
  }

  remove(entry) {
    const { group, lo, hi } = entry.indexed;
    const index = this.groups.get(group);
    index.remove(lo, hi, entry);
    if (index.nodes.size === 0) this.groups.delete(group); // or every category name that a URL ever had keeps an index
    this.entries.delete(entry);
    this.stats.tags--;
  }

  affected(change) {
    const candidates = this.matcher === 'scan' ? this.entries : this.#stab(change);
    this.stats.entriesTested += candidates.size;
    return [...candidates].filter((e) => this.touches(e, change));
  }

  /** Both images, each in its own category and in the group of all categories. */
  #stab(change) {
    const out = new Set();
    for (const row of [change.old, change.new]) {
      if (!row) continue;
      for (const group of [row.category, ANY]) {
        const index = this.groups.get(group);
        if (!index) continue;
        index.stab(row.price, out);
        this.stats.nodesRead += NODES_PER_STAB;
      }
    }
    return out;
  }

  touches(entry, change) {
    return affects(entry.query, entry.footprint, change);
  }
}

/**
 * Group versions: the key ends in the version of the query's category, and a
 * write adds one to it. Old entries are never deleted, only never asked for
 * again; the LRU removes them. Because the version is read BEFORE the
 * database, an answer from an old read is filed under an old version, so the
 * store race cannot happen.
 */
export class GroupVersions extends TtlOnly {
  constructor() {
    super();
    this.name = 'groups';
    this.missesChanges = false;
    this.versions = new Map();
  }

  keyOf(q) {
    return `${q.key}@${this.versions.get(q.category ?? ANY) ?? 0}`;
  }

  affected(change) {
    // Both images: a product that changes category changes two groups.
    const groups = new Set([ANY, change.old?.category, change.new?.category]);
    groups.delete(undefined);
    for (const g of groups) this.versions.set(g, (this.versions.get(g) ?? 0) + 1);
    this.stats.nodesRead += groups.size;
    return [];
  }
}

/**
 * In-place updates: a count moves by one, a first page gets the row inserted,
 * replaced or removed. The cache keeps `headroom` more rows than the page
 * shows. When rows leave and the page would run short, the next row is
 * unknown, `update` answers false and the entry is dropped: the next read
 * asks the database again. Pages with an OFFSET are always dropped, because
 * the row that slides into them was never read.
 */
export class InPlace extends RangeTags {
  /** @param {{headroom?: number}} [o] */
  constructor({ headroom = 5 } = {}) {
    super();
    this.name = 'inplace';
    this.headroom = headroom;
    this.stats.updated = 0;
    this.stats.fallbacks = 0;
  }

  fetchLimit(q) {
    return q.kind === 'list' && q.offset === 0 ? q.limit + this.headroom : q.limit;
  }

  update(entry, change) {
    const q = entry.query;
    const now = change.new && matches(q, change.new) ? visible(change.new) : null;
    if (q.kind === 'count') {
      entry.count += now ? 1 : -1;
      entry.ids = now ? [...entry.ids, change.id] : entry.ids.filter((id) => id !== change.id);
    } else if (q.offset > 0 || !this.#updatePage(q, entry, change.id, now)) {
      this.stats.fallbacks++;
      return false;
    }
    entry.lsn = change.lsn;
    this.stats.updated++;
    return true;
  }

  #updatePage(q, entry, id, now) {
    // `boundary` says how far the kept rows are complete. It stays where it
    // is when a row leaves, even if that row was the boundary itself.
    let { boundary } = entry.footprint;
    const rows = entry.rows.filter((r) => r.id !== id);
    if (now && (boundary === null || comparePosition(q, now, boundary) <= 0)) {
      const at = rows.findIndex((r) => comparePosition(q, now, r) < 0);
      rows.splice(at === -1 ? rows.length : at, 0, now);
    }
    const keep = q.limit + this.headroom;
    if (rows.length > keep) {
      rows.length = keep;
      boundary = rows[keep - 1];
    }
    if (rows.length < q.limit && boundary !== null) return false;
    entry.rows = rows;
    entry.ids = rows.map((r) => r.id); // nothing here matches by id, but `explain` shows them
    entry.footprint = { ...entry.footprint, boundary };
    return true;
  }
}

/** Strategies by name, for the server's STRATEGY setting. */
export const STRATEGIES = Object.freeze({
  ttl: () => new TtlOnly(),
  rows: () => new RowTags(),
  ranges: () => new RangeTags(),
  groups: () => new GroupVersions(),
  inplace: () => new InPlace(),
});
