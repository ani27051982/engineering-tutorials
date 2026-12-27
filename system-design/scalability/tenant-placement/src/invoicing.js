/**
 * The product: invoices of companies, large and small. Every invoice belongs to a branch of the company (its shops,
 * its countries), and each branch counts its own invoice numbers. That second key is there from the first day,
 * because a company that outgrows every server can only be split along it (worked example 8).
 *
 *   POST /invoices {branch, customer, cents}   one row; an Idempotency-Key makes a repeat harmless
 *   GET  /invoices/{id}                        by primary key
 *   GET  /invoices?branch=berlin&limit=20      newest first
 *   POST /invoices/{id}/move {branch}          two rows in one commit: cancelled here, written there
 *   POST /invoices/{id}/cancel
 *   GET  /totals                               number and sum of all open invoices
 *   GET  /reports/largest                      the ten largest open ones. Its query has forgotten the customer, on purpose
 * @module invoicing
 *
 * @author Animesh Kumar Dubey
 */

import { Refused } from './errors.js';

const BRANCH = /^[a-z][a-z0-9]{0,19}$/;
const ID = /^([a-z][a-z0-9]{0,19})-(\d{1,9})$/;

const bad = (message) => new Refused(400, 'bad_request', message);
const plain = ({ tenant, ...row }) => row; // the customer knows who they are

/** The columns that a client may set, checked. */
function readBody(text, fields) {
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    throw bad('the body must be JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw bad('the body must be a JSON object');
  // An unknown field is refused, not ignored: whoever sends "tenant" should learn that it does nothing.
  for (const name of Object.keys(body)) if (!fields.includes(name)) throw bad(`unknown field ${name.slice(0, 40)}`);
  // The type as well: a pattern turns what it is given into text, and ["berlin"] would pass as "berlin". Invoice numbers
  // are counted per branch, and an array is a branch that nobody has counted for: every invoice would be number 1.
  if (fields.length > 0 && (typeof body.branch !== 'string' || !BRANCH.test(body.branch))) throw bad('branch must be a short lower case name');
  return body;
}

/**
 * Which operation a request is, and which branch it is about. The router needs the branch to find the right part of a
 * split customer, so this is the one place that both agree on.
 * @param {{method: string, path: string, query?: string, body?: string}} r
 * @returns {{name: string, write: boolean, branch: string|null, id?: string, body?: object, limit?: number}}
 */
export function parse({ method, path, query = '', body }) {
  if (path === '/invoices' && method === 'POST') {
    const b = readBody(body, ['branch', 'customer', 'cents']);
    if (typeof b.customer !== 'string' || b.customer.length === 0 || b.customer.length > 80) throw bad('customer must be a name');
    if (!Number.isInteger(b.cents) || b.cents < 1 || b.cents > 1e9) throw bad('cents must be a whole number from 1 to 1,000,000,000');
    return { name: 'create', write: true, branch: b.branch, body: b };
  }
  if (path === '/invoices' && method === 'GET') {
    const q = new URLSearchParams(query);
    const branch = q.get('branch');
    const limit = Number(q.get('limit') ?? 20);
    if (branch !== null && !BRANCH.test(branch)) throw bad('branch must be a short lower case name');
    if (!Number.isInteger(limit) || limit < 1 || limit > 100) throw bad('limit must be 1 to 100');
    return { name: 'list', write: false, branch, limit };
  }
  if (path === '/totals' && method === 'GET') return { name: 'totals', write: false, branch: null };
  if (path === '/reports/largest' && method === 'GET') return { name: 'largest', write: false, branch: null };
  const [, id, action] = /^\/invoices\/([^/]{1,40})(\/move|\/cancel)?$/.exec(path) ?? [];
  const [, branch] = ID.exec(id ?? '') ?? [];
  if (branch && !action && method === 'GET') return { name: 'read', write: false, branch, id };
  if (branch && action === '/move' && method === 'POST') return { name: 'move', write: true, branch, id, body: readBody(body, ['branch']) };
  if (branch && action === '/cancel' && method === 'POST') return { name: 'cancel', write: true, branch, id, body: readBody(body || '{}', []) };
  throw new Refused(404, 'not_found', 'no such page');
}

/** Same request, same text: a key may not be used for something else. */
const fingerprint = (op) => JSON.stringify([op.name, op.id ?? null, op.body]);

function create(s, op, { tenant, now }) {
  const number = s.nextNumber(op.body.branch);
  const row = { tenant, id: `${op.body.branch}-${number}`, branch: op.body.branch, customer: op.body.customer, cents: op.body.cents, state: 'open', at: now };
  s.put(row);
  return row;
}

function openInvoice(s, id) {
  const row = s.get(id);
  if (row?.state !== 'open') throw new Refused(409, 'not_open', 'there is no open invoice with this number');
  return row;
}

function cancel(s, op) {
  const row = { ...openInvoice(s, op.id), state: 'cancelled' };
  s.put(row);
  return row;
}

function move(s, op, { tenant, now }) {
  const old = openInvoice(s, op.id);
  const row = create(s, { body: { branch: op.body.branch, customer: old.customer, cents: old.cents } }, { tenant, now });
  s.put({ ...old, state: 'cancelled' });
  return row;
}

const WRITES = { create, move, cancel };
const numberOf = (row) => Number(row.id.slice(row.id.lastIndexOf('-') + 1));
/** Newest first. Within one millisecond the number decides, as a number: as text, berlin-9 would be newer than berlin-10. */
const newest = (a, b) => b.at - a.at || (a.branch === b.branch ? numberOf(b) - numberOf(a) : a.branch < b.branch ? 1 : -1);

const READS = {
  read(s, op) {
    const row = s.get(op.id);
    if (!row) throw new Refused(404, 'not_found', 'no such invoice');
    return plain(row);
  },
  list: (s, op) => ({ invoices: s.select((r) => op.branch === null || r.branch === op.branch).sort(newest).slice(0, op.limit).map(plain) }),
  totals(s) {
    const open = s.select((r) => r.state === 'open');
    return { invoices: open.length, cents: open.reduce((sum, r) => sum + r.cents, 0) };
  },
  // "SELECT customer, cents FROM invoices WHERE state = 'open' ORDER BY cents DESC LIMIT 10": nobody thought of the tenant here.
  largest: (s) => ({ largest: s.select((r) => r.state === 'open').sort((a, b) => b.cents - a.cents || (a.id < b.id ? -1 : 1)).slice(0, 10).map(({ customer, cents }) => ({ customer, cents })) }),
};

/**
 * Runs one operation inside one transaction.
 * @param {object} session @param {object} op from `parse` @param {{tenant: string, now: number, key?: string}} who
 * @returns {{status: number, body: object}}
 */
export function execute(session, op, who) {
  if (!op.write) return { status: 200, body: READS[op.name](session, op) };
  const request = fingerprint(op);
  const before = who.key === undefined ? undefined : session.key(who.key);
  if (before) {
    if (before.request !== request) throw new Refused(422, 'key_reused', 'this Idempotency-Key was used for another request');
    return { status: 200, body: before.answer };
  }
  const answer = plain(WRITES[op.name](session, op, who));
  // The key goes where a repeat of this request will go: to the branch in the request.
  if (who.key !== undefined) session.remember(who.key, { request, branch: op.branch, answer });
  return { status: 201, body: answer };
}

/** How a list or a sum over all parts of a split customer is put together again. */
export const MERGE = {
  list: (parts, op) => ({ invoices: parts.flatMap((p) => p.invoices).sort(newest).slice(0, op.limit) }),
  totals: (parts) => parts.reduce((a, b) => ({ invoices: a.invoices + b.invoices, cents: a.cents + b.cents })),
  largest: (parts) => ({ largest: parts.flatMap((p) => p.largest).sort((a, b) => b.cents - a.cents).slice(0, 10) }),
};
