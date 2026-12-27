/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Database } from '../../src/database.js';
import { MERGE, execute, parse } from '../../src/invoicing.js';
import { refused } from '../helpers.js';

const post = (path, body) => ({ method: 'POST', path, body: typeof body === 'string' ? body : JSON.stringify(body) });
const get = (path, query) => ({ method: 'GET', path, query });
const invoice = { branch: 'berlin', customer: 'Mia', cents: 1200 };

/** The product on one database. */
function shop() {
  const db = new Database('s1');
  db.create('acme', 'acme', 1);
  let now = 0;
  return (request, key) => db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (s) => execute(s, parse(request), { tenant: 'acme', now: ++now, key }));
}

describe('what a request is', () => {
  it('knows its operation and its branch', () => {
    assert.deepEqual(parse(post('/invoices', invoice)), { name: 'create', write: true, branch: 'berlin', body: invoice });
    assert.deepEqual(parse(get('/invoices', 'branch=rome&limit=5')), { name: 'list', write: false, branch: 'rome', limit: 5 });
    assert.deepEqual(parse(get('/invoices', '')), { name: 'list', write: false, branch: null, limit: 20 });
    assert.equal(parse(get('/invoices/berlin-7')).branch, 'berlin');
    assert.deepEqual(parse(post('/invoices/berlin-7/move', { branch: 'rome' })), { name: 'move', write: true, branch: 'berlin', id: 'berlin-7', body: { branch: 'rome' } });
    assert.equal(parse(post('/invoices/berlin-7/cancel', '')).name, 'cancel');
    assert.deepEqual([parse(get('/totals')).branch, parse(get('/reports/largest')).branch], [null, null]);
  });

  for (const [what, body] of [
    ['no JSON', '{'], ['no object', '[]'], ['null', 'null'], ['no branch', { customer: 'M', cents: 1 }], ['a branch with a path in it', { ...invoice, branch: '../x' }], ['a branch in a list', { ...invoice, branch: ['berlin'] }], ['no customer', { branch: 'rome', cents: 1 }],
    ['a customer without letters', { ...invoice, customer: '' }], ['a customer that is too long', { ...invoice, customer: 'x'.repeat(81) }], ['cents as text', { ...invoice, cents: '5' }], ['nothing to pay', { ...invoice, cents: 0 }],
    ['too much', { ...invoice, cents: 1e10 }], ['a field that claims a customer', { ...invoice, tenant: 'bolt' }],
  ]) it(`${what} is a bad request`, () => refused('bad_request', () => parse(post('/invoices', body))));

  it('bad queries and unknown pages', async () => {
    for (const q of ['limit=0', 'limit=101', 'limit=x', 'branch=A']) await refused('bad_request', () => parse(get('/invoices', q)));
    for (const r of [get('/'), get('/invoices/berlin'), get('/invoices/berlin-1/move'), post('/invoices/berlin-1', invoice), get('/invoices/a-1/b'), { method: 'PUT', path: '/invoices' }]) await refused('not_found', () => parse(r));
  });
});

describe('invoices', () => {
  it('numbers without gaps, for each branch', () => {
    const ask = shop();
    const ids = ['berlin', 'berlin', 'rome', 'berlin'].map((branch) => ask(post('/invoices', { ...invoice, branch })).body.id);
    assert.deepEqual(ids, ['berlin-1', 'berlin-2', 'rome-1', 'berlin-3']);
    assert.deepEqual(ask(get('/invoices', 'branch=berlin&limit=2')).body.invoices.map((r) => r.id), ['berlin-3', 'berlin-2']);
    assert.deepEqual(ask(get('/invoices')).body.invoices.map((r) => r.id), ['berlin-3', 'rome-1', 'berlin-2', 'berlin-1']);
    assert.equal(ask(get('/invoices/rome-1')).body.customer, 'Mia');
    assert.equal(ask(get('/invoices/rome-1')).body.tenant, undefined);
  });

  it('the same key gives the same answer, and no second invoice', async () => {
    const ask = shop();
    const first = ask(post('/invoices', invoice), 'k');
    const again = ask(post('/invoices', invoice), 'k');
    assert.deepEqual([first.status, again.status], [201, 200]);
    assert.deepEqual(again.body, first.body);
    assert.equal(ask(get('/totals')).body.invoices, 1);
    await refused('key_reused', () => ask(post('/invoices', { ...invoice, cents: 5 }), 'k'));
  });

  it('a change of branch cancels here and writes there, and its key works like any other', async () => {
    const ask = shop();
    ask(post('/invoices', invoice));
    const moved = ask(post('/invoices/berlin-1/move', { branch: 'rome' }), 'm');
    assert.equal(moved.body.id, 'rome-1');
    assert.deepEqual(ask(post('/invoices/berlin-1/move', { branch: 'rome' }), 'm').body, moved.body);
    assert.deepEqual(ask(get('/totals')).body, { invoices: 1, cents: 1200 });
    assert.equal(ask(get('/invoices/berlin-1')).body.state, 'cancelled');
    await refused('not_open', () => ask(post('/invoices/berlin-1/move', { branch: 'rome' })));
    await refused('not_open', () => ask(post('/invoices/berlin-9/cancel', '')));
    assert.equal(ask(post('/invoices/rome-1/cancel', '{}')).body.state, 'cancelled');
    assert.deepEqual(ask(get('/totals')).body, { invoices: 0, cents: 0 });
    await refused('not_found', () => ask(get('/invoices/berlin-9')));
  });

  it('the largest ten', () => {
    const ask = shop();
    for (let i = 1; i <= 12; i++) ask(post('/invoices', { ...invoice, cents: i % 7 + 1 }));
    const { largest } = ask(get('/reports/largest')).body;
    assert.deepEqual(largest.map((r) => r.cents), [7, 6, 6, 5, 5, 4, 4, 3, 3, 2]);
  });

  it('a cancelled invoice is not among the largest, and one that changed its branch is there once', () => {
    const ask = shop();
    for (const cents of [900, 800, 5]) ask(post('/invoices', { ...invoice, cents }));
    ask(post('/invoices/berlin-1/move', { branch: 'rome' }));
    ask(post('/invoices/berlin-2/cancel', ''));
    assert.deepEqual(ask(get('/reports/largest')).body.largest.map((r) => r.cents), [900, 5]);
  });

  it('newest first, also within one millisecond', () => {
    const db = new Database('s1');
    db.create('acme', 'acme', 1);
    const ask = (request) => db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (s) => execute(s, parse(request), { tenant: 'acme', now: 7 }));
    for (let i = 0; i < 11; i++) ask(post('/invoices', invoice));
    ask(post('/invoices', { ...invoice, branch: 'rome' }));
    assert.deepEqual(ask(get('/invoices', 'limit=4')).body.invoices.map((r) => r.id), ['rome-1', 'berlin-11', 'berlin-10', 'berlin-9']);
  });
});

it('answers of several parts become one', () => {
  const row = (id, at) => ({ id, at });
  assert.deepEqual(MERGE.list([{ invoices: [row('a-2', 5), row('a-1', 1)] }, { invoices: [row('b-1', 3)] }], { limit: 2 }).invoices.map((r) => r.id), ['a-2', 'b-1']);
  assert.deepEqual(MERGE.totals([{ invoices: 1, cents: 5 }, { invoices: 2, cents: 7 }, { invoices: 0, cents: 0 }]), { invoices: 3, cents: 12 });
  assert.deepEqual(MERGE.largest([{ largest: [{ cents: 9 }, { cents: 2 }] }, { largest: [{ cents: 5 }] }]).largest.map((r) => r.cents), [9, 5, 2]);
});
