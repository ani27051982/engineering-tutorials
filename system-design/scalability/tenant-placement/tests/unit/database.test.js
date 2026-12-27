/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Database, newerToken } from '../../src/database.js';
import { refused } from '../helpers.js';

const row = (tenant, n, more = {}) => ({ tenant, id: `main-${n}`, branch: 'main', customer: `c${n}`, cents: n, state: 'open', at: n, ...more });
const acme = { unit: 'acme', tenant: 'acme', epoch: 1 };
const bolt = { unit: 'bolt', tenant: 'bolt', epoch: 1 };

/** acme with two rows and bolt with one, on one server. */
function shared(options) {
  const db = new Database('s1', options);
  db.create('acme', 'acme', 1);
  db.create('bolt', 'bolt', 1);
  db.transaction(acme, (s) => [1, 2].forEach((n) => s.put(row('acme', n))));
  db.transaction(bolt, (s) => s.put(row('bolt', 1)));
  return db;
}

describe('one customer per session', () => {
  it('a query without a filter gets the rows of this customer only', () => {
    const db = shared();
    assert.deepEqual(db.transaction(acme, (s) => s.select()).map((r) => r.tenant), ['acme', 'acme']);
    assert.deepEqual(db.transaction(bolt, (s) => s.select((r) => r.tenant === 'acme')), [], 'also not when it asks for somebody else');
    assert.equal(db.rows, 3);
  });

  it('the primary key of somebody else is not found, and the same key can exist twice', () => {
    const db = shared();
    assert.equal(db.transaction(bolt, (s) => s.get('main-2')), undefined);
    assert.equal(db.transaction(bolt, (s) => s.get('main-1')).tenant, 'bolt');
  });

  it('a row with the name of somebody else is not written', () => {
    const db = shared();
    assert.throws(() => db.transaction(acme, (s) => s.put(row('bolt', 9))), /another customer/);
    assert.equal(db.rows, 3);
  });

  it('a stored row cannot be changed from outside', () => {
    const db = shared();
    assert.throws(() => (db.transaction(acme, (s) => s.get('main-1')).cents = 5), TypeError);
  });
});

describe('who is served', () => {
  it('only the owner at the right epoch', async () => {
    const db = shared();
    for (const who of [{ ...acme, epoch: 2 }, { ...acme, epoch: 0 }, { ...acme, tenant: 'bolt' }, { unit: 'corner', tenant: 'corner', epoch: 1 }]) await refused('not_here', () => db.transaction(who, () => 1));
  });

  it('nobody while the customer is fenced or arriving, and the new address after they have left', async () => {
    const db = shared();
    const to = { unit: 'acme', tenant: 'acme' };
    db.fence({ ...to, token: [1, 1, 1] });
    await refused('paused', () => db.transaction(acme, () => 1));
    db.leave({ ...to, token: [1, 1, 2], movedTo: { server: 's2', epoch: 2 } });
    const err = await refused('moved', () => db.transaction(acme, () => 1));
    assert.deepEqual([err.nothingDone, err.more.movedTo.server, db.rows], [true, 's2', 1]);
    db.stage({ ...to, token: [2, 1, 1] });
    await refused('paused', () => db.transaction(acme, () => 1));
  });

  it('a customer who has signed out leaves nothing', async () => {
    const db = shared();
    db.drop('acme');
    assert.equal(db.rows, 1);
    await refused('not_here', () => db.transaction(acme, () => 1));
  });
});

describe('steps of a move', () => {
  const to = { unit: 'acme', tenant: 'acme' };

  it('snapshot and log together are the source as it is at the end', () => {
    const [from, target] = [shared(), new Database('s2')];
    let n = 0;
    const token = () => [1, 1, ++n];
    target.stage({ ...to, token: token() });
    assert.equal(from.follow({ ...to, token: token() }).rows, 2);
    // Between the snapshot and its pages: a new row, a changed row, a key.
    from.transaction(acme, (s) => {
      s.put(row('acme', 3));
      s.put(row('acme', 1, { state: 'cancelled' }));
      s.remember('k', { request: 'r', branch: 'main', answer: { id: 'main-3' } });
    });
    const page = from.page({ unit: 'acme', from: 0, limit: 1 });
    assert.deepEqual([page.changes.length, page.left], [1, 1]);
    target.import({ ...to, token: token(), changes: page.changes });
    target.import({ ...to, token: token(), changes: from.page({ unit: 'acme', from: 1, limit: 10 }).changes });
    const log = from.changes({ unit: 'acme', from: 0, limit: 10 });
    assert.deepEqual([log.changes.length, log.left], [3, 0]);
    assert.notDeepEqual(target.digest({ unit: 'acme' }), from.digest({ unit: 'acme' }));
    for (let i = 0; i < 2; i++) target.import({ ...to, token: token(), changes: log.changes }); // twice does no harm
    assert.deepEqual(target.digest({ unit: 'acme' }), from.digest({ unit: 'acme' }));
    target.open({ ...to, token: token(), epoch: 2 });
    const now = { ...acme, epoch: 2 };
    assert.equal(target.transaction(now, (s) => s.nextNumber('main')), 4, 'the numbers go on');
    assert.equal(target.transaction(now, (s) => s.key('k')).answer.id, 'main-3', 'and the keys are there');
    assert.equal(target.transaction(now, (s) => s.key('other')), undefined);
  });

  it('a digest sees one cent, one state, one key', () => {
    const base = shared().digest({ unit: 'acme' });
    const change = (work) => {
      const db = shared();
      db.transaction(acme, work);
      return db.digest({ unit: 'acme' });
    };
    assert.notEqual(change((s) => s.put(row('acme', 1, { cents: 2 }))).hash, base.hash);
    assert.notEqual(change((s) => s.put(row('acme', 1, { state: 'cancelled' }))).hash, base.hash);
    assert.notEqual(change((s) => s.remember('k', { request: 'r', branch: 'main', answer: {} })).hash, base.hash);
    assert.deepEqual(change(() => {}), base);
  });

  it('for a split, a digest covers one part', () => {
    const db = shared();
    db.transaction(acme, (s) => {
      s.put(row('acme', 1, { id: 'side-1', branch: 'side' }));
      s.remember('k', { request: 'r', branch: 'side', answer: {} });
    });
    const cut = { units: ['acme/1', 'acme/2'], branches: { main: 0, side: 1 } };
    const [one, two] = ['acme/1', 'acme/2'].map((part) => db.digest({ unit: 'acme', cut, part }));
    assert.deepEqual([one.rows, one.keys, two.rows, two.keys], [2, 0, 1, 1]);
  });

  it('commands in the wrong state are refused', async () => {
    const db = shared();
    let n = 0;
    const next = () => ({ ...to, token: [1, 1, ++n] });
    await refused('already_here', () => db.stage(next()));
    await refused('not_staged', () => db.import({ ...next(), changes: [] }));
    await refused('no_copy', () => db.changes({ unit: 'acme', from: 0, limit: 1 }));
    await refused('no_copy', () => db.page({ unit: 'nobody', from: 0, limit: 1 }));
    db.fence(next());
    await refused('not_open', () => db.fence(next()));
    await refused('not_open', () => db.follow(next()));
    await refused('already_here', () => db.stage(next()));
    db.leave(next());
    await refused('no_rows', () => db.open({ ...next(), epoch: 1 }));
  });

  it('only a newer token counts, field by field', async () => {
    assert.deepEqual([[[1, 1, 2], [1, 1, 1]], [[2, 1, 1], [1, 9, 9]], [[1, 1, 1], [1, 1, 1]], [[1, 1, 9], [1, 2, 1]]].map(([a, b]) => newerToken(a, b)), [true, true, false, false]);
    const db = shared();
    db.fence({ ...to, token: [5, 2, 1] });
    await refused('old_command', () => db.open({ ...to, token: [5, 1, 9], epoch: 1 }));
    assert.equal(db.stateOf('acme'), 'fenced');
  });

  it('knows what moves have left behind', () => {
    const db = shared();
    assert.deepEqual(db.leftovers(), []);
    db.fence({ ...to, token: [1, 1, 1] });
    db.stage({ unit: 'corner', tenant: 'corner', token: [2, 1, 1] });
    assert.deepEqual(db.leftovers(), [{ unit: 'acme', tenant: 'acme', token: [1, 1, 1] }, { unit: 'corner', tenant: 'corner', token: [2, 1, 1] }]);
  });
});
