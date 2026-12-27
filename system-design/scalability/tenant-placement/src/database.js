/**
 * The database of one place: shared tables in which every row carries the tenant's name, in memory. Two rules are
 * kept here and not in the code above, because the code above changes every week:
 *
 *   1. A session belongs to one customer. Every read gets the customer's filter added, whether the query asks for it
 *      or not, and a row of somebody else cannot be written. In PostgreSQL this is row level security.
 *   2. Whether this database owns the customer is looked up in the same commit as the read or write. So a write is
 *      either in the copy that moves away, or it is refused.
 *
 * What is moved from place to place is a *unit*: one customer, or one part of a customer that is too big for a server.
 * @module database
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { Refused } from './errors.js';
import { unitOf } from './placement-map.js';

/** One 32-bit number for a row, whatever the order of its fields. */
function rowHash(value) {
  const text = JSON.stringify(Object.entries(value).sort(([a], [b]) => (a < b ? -1 : 1)));
  return createHash('sha256').update(text).digest().readUInt32BE(0);
}

/** Tokens are compared field by field: move, term, step. @returns {boolean} whether a is newer than b */
export function newerToken(a, b) {
  const i = a.findIndex((n, k) => n !== b[k]);
  return i >= 0 && a[i] > b[i];
}

const FIRST = Object.freeze([0, 0, 0]);

/** The rows of one customer, or of one part of a customer, and who owns them. */
class Unit {
  constructor(name, tenant) {
    this.name = name;
    this.tenant = tenant;
    this.state = 'absent'; // absent, staged, open, fenced, left
    this.epoch = 0;
    this.token = FIRST;
    this.movedTo = null;
    this.clear();
  }

  clear() {
    this.keys = new Map(); // idempotency key -> { request, branch, answer }
    this.numbers = new Map(); // branch -> last invoice number
    this.sums = new Map(); // branch -> { rows, cents, keys, hash } of everything in it, kept up to date with every write
    this.snapshot = null; // the rows at one moment, and
    this.log = null; // whole rows as they are after each later change. Both only while a copy is being made
  }
}

/** The tables of one server. The object survives the crash of the server, as a disk does. */
export class Database {
  /**
   * @param {string} name
   * @param {{rowSecurity?: boolean, onChange?: (db: Database, unit: Unit) => void}} [o] `rowSecurity: false` shows what happens
   *   without rule 1; `onChange` lets a test look at every change of an owner
   */
  constructor(name, { rowSecurity = true, onChange = () => {} } = {}) {
    Object.assign(this, { name, rowSecurity, onChange });
    this.units = new Map();
    this.invoices = new Map(); // unit -> Map(id -> row). Together they are the shared table
  }

  /** Deletes a customer who has left the company, with everything. @param {string} unit */
  drop(unit) {
    const u = this.units.get(unit);
    this.units.delete(unit);
    this.invoices.delete(unit);
    u.state = 'absent';
    this.onChange(this, u);
  }

  /** @param {string} unit @returns {string} */
  stateOf(unit) {
    return this.units.get(unit)?.state ?? 'absent';
  }

  /** Rows on this server, all customers together. @returns {number} */
  get rows() {
    let n = 0;
    for (const t of this.invoices.values()) n += t.size;
    return n;
  }

  /** A new customer, empty and open. */
  create(unit, tenant, epoch) {
    const u = this.#unit(unit, tenant);
    u.state = 'open';
    u.epoch = epoch;
    this.invoices.set(unit, new Map());
    this.onChange(this, u);
  }

  /**
   * One transaction for one customer. Checks the owner, then runs `work`, with nothing in between.
   * @template T @param {{unit: string, tenant: string, epoch: number}} who @param {(s: Session) => T} work @returns {T}
   */
  transaction({ unit, tenant, epoch }, work) {
    const u = this.units.get(unit);
    if (u?.state === 'left') throw new Refused(421, 'moved', 'the customer lives elsewhere', { movedTo: u.movedTo });
    if (u?.state === 'fenced' || u?.state === 'staged') throw new Refused(503, 'paused', 'the customer is being moved');
    // An older epoch is a customer who has been away and is back: the caller's map is old. A newer one means that this
    // database is the old one. In both cases somebody else may be right, so nothing is served.
    if (u?.state !== 'open' || u.epoch !== epoch || u.tenant !== tenant) throw new Refused(421, 'not_here', 'this server does not host the customer');
    return work(new Session(this, u));
  }

  // -- the steps of a move; every command carries a token, and an old token is refused ------------------------------

  /** Accepts a command if it is newer than all before. A mover that wakes up too late has an old one. */
  #command(unit, tenant, token) {
    const u = this.#unit(unit, tenant);
    if (!newerToken(token, u.token)) throw new Refused(409, 'old_command', `a newer command than ${token.join('.')} was here`);
    u.token = token;
    return u;
  }

  /** Target: makes room for a copy; what an earlier attempt has left is wiped. */
  stage({ unit, tenant, token }) {
    const u = this.#command(unit, tenant, token);
    if (u.state === 'open' || u.state === 'fenced') throw new Refused(409, 'already_here', 'the customer lives here');
    u.clear();
    u.state = 'staged';
    this.invoices.set(unit, new Map());
    this.onChange(this, u);
    return {};
  }

  /** Source: keeps the rows as they are now, and writes down every change from now on. */
  follow({ unit, tenant, token }) {
    const u = this.#command(unit, tenant, token);
    if (u.state !== 'open') throw new Refused(409, 'not_open', 'the customer is not open here');
    u.snapshot = [...this.invoices.get(unit).values()].map((row) => ({ row })).concat([...u.keys].map(([key, v]) => ({ key, ...v })));
    u.log = [];
    return { rows: u.snapshot.length };
  }

  /** Source: a piece of the snapshot. Customers go on writing; what they write is in the log. */
  page({ unit, from, limit }) {
    return this.#piece(unit, 'snapshot', from, limit);
  }

  /** Source: the changes since the snapshot, from a position on. */
  changes({ unit, from, limit }) {
    return this.#piece(unit, 'log', from, limit);
  }

  #piece(unit, what, from, limit) {
    const list = this.units.get(unit)?.[what] ?? null;
    if (list === null) throw new Refused(409, 'no_copy', 'no copy of this customer is being made');
    return { changes: list.slice(from, from + limit), left: Math.max(0, list.length - from - limit) };
  }

  /** Target: writes a piece of the copy. Whole rows, so writing one twice does no harm. */
  import({ unit, tenant, token, changes }) {
    const u = this.#command(unit, tenant, token);
    if (u.state !== 'staged') throw new Refused(409, 'not_staged', 'there is no copy to add to');
    for (const c of changes) apply(this.invoices.get(unit), u, c);
    return {};
  }

  /** Source: from this commit on nothing is served for the customer here. Reads neither: the new place may be open. */
  fence({ unit, tenant, token }) {
    const u = this.#command(unit, tenant, token);
    if (u.state !== 'open') throw new Refused(409, 'not_open', 'the customer is not open here');
    u.state = 'fenced';
    this.onChange(this, u);
    return {};
  }

  /**
   * Both sides: a fingerprint of the rows; with `cut`, of the rows that belong to one part of a split customer. It is
   * asked for behind the fence, while the customer waits, so no row is read for it: the sums are there already.
   */
  digest({ unit, cut = null, part = unit }) {
    const d = nothing();
    for (const [branch, s] of this.units.get(unit).sums) if (cut === null || unitOf(cut, branch) === part) addTo(d, s);
    return d;
  }

  /** The new owner starts to serve, or the old one goes on after a move was called off. */
  open({ unit, tenant, token, epoch }) {
    const u = this.#command(unit, tenant, token);
    if (u.state === 'left' || u.state === 'absent') throw new Refused(409, 'no_rows', 'there is nothing to open');
    u.state = 'open';
    u.epoch = epoch;
    u.snapshot = u.log = null;
    this.onChange(this, u);
    return {};
  }

  /** The old owner forgets the rows and keeps an address. A target whose move was called off keeps nothing. */
  leave({ unit, tenant, token, movedTo = null }) {
    const u = this.#command(unit, tenant, token);
    u.clear();
    u.state = movedTo === null ? 'absent' : 'left';
    u.movedTo = movedTo;
    this.invoices.delete(unit);
    this.onChange(this, u);
    return {};
  }

  /** What moves have left lying around on this server: copies that were never opened, sources that never closed. */
  leftovers() {
    return [...this.units.values()].filter((u) => u.state === 'staged' || u.state === 'fenced').map(({ name, tenant, token }) => ({ unit: name, tenant, token }));
  }

  #unit(name, tenant) {
    if (!this.units.has(name)) this.units.set(name, new Unit(name, tenant));
    return this.units.get(name);
  }
}

const nothing = () => ({ rows: 0, cents: 0, keys: 0, hash: 0 });

/** Adds sums to others, or takes them out again. The hashes are added up, so their order does not matter. */
function addTo(sums, s, times = 1) {
  for (const field of ['rows', 'cents', 'keys']) sums[field] += s[field] * times;
  sums.hash = (sums.hash + s.hash * times) >>> 0;
}

/** Counts a row or a key into the sums of its branch, or out of them. */
function count(unit, change, times) {
  const { branch, cents } = change.row ?? { branch: change.branch, cents: 0 };
  if (!unit.sums.has(branch)) unit.sums.set(branch, nothing());
  addTo(unit.sums.get(branch), change.row ? { rows: 1, cents, keys: 0, hash: rowHash(change.row) } : { rows: 0, cents, keys: 1, hash: rowHash(change) }, times);
}

/** Puts one change into the tables; the same change again leaves them as they are. */
function apply(table, unit, change) {
  if (change.row) {
    const { row } = change;
    if (table.has(row.id)) count(unit, { row: table.get(row.id) }, -1);
    count(unit, change, 1);
    table.set(row.id, row);
    const n = Number(row.id.slice(row.id.lastIndexOf('-') + 1));
    unit.numbers.set(row.branch, Math.max(unit.numbers.get(row.branch) ?? 0, n));
  } else {
    const { key, ...value } = change;
    if (unit.keys.has(key)) count(unit, { key, ...unit.keys.get(key) }, -1);
    count(unit, change, 1);
    unit.keys.set(key, value);
  }
}

/** What the product's code gets: tables with one customer in them. It cannot name another one. */
class Session {
  #db;
  #unit;

  constructor(db, unit) {
    this.#db = db;
    this.#unit = unit;
  }

  /**
   * `SELECT * FROM invoices WHERE <filter>`, and the database adds `AND tenant = <this one>`.
   * @param {(row: object) => boolean} [filter] a query that forgets the customer still gets only this customer's rows
   * @returns {object[]}
   */
  select(filter = () => true) {
    const tables = this.#db.rowSecurity ? [this.#db.invoices.get(this.#unit.name)] : this.#db.invoices.values();
    const out = [];
    for (const table of tables) for (const row of table.values()) if (filter(row)) out.push(row);
    return out;
  }

  /** By primary key. @param {string} id @returns {object|undefined} */
  get(id) {
    return this.#db.invoices.get(this.#unit.name).get(id);
  }

  /** Writes a row. The database checks the customer's name in it, or a wrong line of code could fill another's books. */
  put(row) {
    if (row.tenant !== this.#unit.tenant) throw new Error('row level security: the row belongs to another customer');
    this.#write({ row: Object.freeze({ ...row }) });
  }

  /** The next invoice number of a branch: no gaps, no doubles. @param {string} branch */
  nextNumber(branch) {
    return (this.#unit.numbers.get(branch) ?? 0) + 1;
  }

  /** @param {string} key an idempotency key @returns {{request: string, branch: string, answer: object}|undefined} */
  key(key) {
    return this.#unit.keys.get(key);
  }

  /** Remembers the answer to a key, in the same commit as the row. */
  remember(key, value) {
    this.#write({ key, ...value });
  }

  #write(change) {
    apply(this.#db.invoices.get(this.#unit.name), this.#unit, change);
    this.#unit.log?.push(change);
  }
}
