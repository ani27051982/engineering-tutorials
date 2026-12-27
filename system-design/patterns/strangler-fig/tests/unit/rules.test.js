/**
 * Routing rules: validation, the decision order, sticky buckets, rule
 * snapshots, rollback and the kill switch.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BUCKETS, bucketOf, hash32 } from '../../src/hash.js';
import { LEGACY_RULE, MAX_HISTORY, RuleStore, decide, makeRules, validateRule } from '../../src/rules.js';

const userIn = (salt, limit, inside) => {
  for (let i = 0; ; i++) if ((bucketOf(`u${i}`, salt) < limit) === inside) return `u${i}`;
};

describe('validateRule', () => {
  it('fills defaults and accepts every mode', () => {
    for (const mode of ['legacy', 'shadow', 'canary', 'new']) assert.equal(validateRule({ mode }).mode, mode);
    assert.equal(validateRule({ mode: 'canary', percent: 10 }).fallback, true);
  });
  it('rejects bad values', () => {
    assert.throws(() => validateRule({ mode: 'sideways' }), RangeError);
    assert.throws(() => validateRule({ mode: 'canary', percent: 101 }), RangeError);
    assert.throws(() => validateRule({ mode: 'canary', percent: -1 }), RangeError);
    assert.throws(() => validateRule({ mode: 'canary', tenants: { acme: 'mars' } }), RangeError);
    assert.throws(() => validateRule({ mode: 'shadow', shadowPercent: 200 }), RangeError);
    assert.throws(() => makeRules({ routes: { orders_delete: { mode: 'new' } } }), RangeError);
  });
  it('every route starts on legacy', () => {
    const r = makeRules();
    for (const rule of Object.values(r.routes)) assert.equal(rule.mode, LEGACY_RULE.mode);
    assert.equal(r.version, 1);
    assert.ok(Object.isFrozen(r) && Object.isFrozen(r.routes.orders_get));
  });
});

describe('decide', () => {
  const rules = makeRules({ routes: { orders_get: { mode: 'canary', percent: 10, tenants: { globex: 'legacy', stark: 'new' }, shadowPercent: 100 } } });
  const inside = userIn(rules.salts.orders, BUCKETS / 10, true);
  const outside = userIn(rules.salts.orders, BUCKETS / 10, false);

  it('a user in the bucket range goes to new, others to legacy (and are shadowed)', () => {
    assert.deepEqual(decide(rules, 'orders_get', { userId: inside }), { backend: 'new', reason: 'percent', shadow: null, ruleVersion: 1 });
    assert.deepEqual(decide(rules, 'orders_get', { userId: outside, requestId: 'r1' }), { backend: 'legacy', reason: 'not_in_canary', shadow: 'new', ruleVersion: 1 });
  });
  it('a tenant pin beats the percentage, both ways', () => {
    assert.equal(decide(rules, 'orders_get', { userId: inside, tenant: 'globex' }).backend, 'legacy');
    assert.equal(decide(rules, 'orders_get', { userId: outside, tenant: 'stark' }).backend, 'new');
    assert.equal(decide(rules, 'orders_get', { userId: outside, tenant: 'stark' }).reason, 'tenant');
  });
  it('the kill switch beats everything and turns shadowing off', () => {
    const d = decide({ ...rules, killSwitch: true }, 'orders_get', { userId: inside, tenant: 'stark' });
    assert.deepEqual([d.backend, d.reason, d.shadow], ['legacy', 'kill_switch', null]);
  });
  it('legacy mode is never shadowed, shadow mode always is unless shadowPercent says less', () => {
    const r = makeRules({ routes: { customers_get: { mode: 'shadow' } } });
    for (let i = 0; i < 50; i++) assert.equal(decide(r, 'customers_get', { requestId: `r${i}` }).shadow, 'new');
    for (let i = 0; i < 50; i++) assert.equal(decide(r, 'orders_get', { requestId: `r${i}` }).shadow, null);
    const off = makeRules({ routes: { customers_get: { mode: 'shadow', shadowPercent: 0 } } });
    for (let i = 0; i < 50; i++) assert.equal(decide(off, 'customers_get', { requestId: `r${i}` }).shadow, null, 'an explicit 0 is 0');
  });
  it('the shadow sample follows the request id, about shadowPercent of requests', () => {
    const r = makeRules({ routes: { orders_get: { mode: 'canary', percent: 0, shadowPercent: 25 } } });
    let n = 0;
    for (let i = 0; i < 4000; i++) if (decide(r, 'orders_get', { userId: 'x', requestId: `req-${i}` }).shadow) n++;
    assert.ok(n > 900 && n < 1100, `${n} of 4000 shadowed`);
  });
  it('the decision is a pure function of the rules and the user (sticky)', () => {
    for (let i = 0; i < 200; i++) {
      const a = decide(rules, 'orders_get', { userId: `u${i}` }).backend;
      for (let k = 0; k < 3; k++) assert.equal(decide(rules, 'orders_get', { userId: `u${i}` }).backend, a);
    }
  });
});

describe('buckets', () => {
  it('hash32 is stable and buckets are uniform', () => {
    assert.equal(hash32('hello'), hash32('hello'));
    const counts = new Array(10).fill(0);
    for (let i = 0; i < 20_000; i++) counts[Math.floor(bucketOf(`user-${i}`, 'orders:m1') / 1000)]++;
    for (const c of counts) assert.ok(c > 1800 && c < 2200, `decile with ${c}`);
  });
  it('raising the percentage keeps everyone already on new (same salt)', () => {
    const users = Array.from({ length: 5000 }, (_, i) => `u${i}`);
    const at = (p) => new Set(users.filter((u) => bucketOf(u, 'orders:m1') < p * 100));
    const ten = at(10);
    const fifty = at(50);
    for (const u of ten) assert.ok(fifty.has(u));
  });
});

describe('RuleStore', () => {
  it('every change is a new frozen snapshot with version + 1, kept in history', () => {
    const s = new RuleStore(makeRules());
    const seen = [];
    s.onChange((r, e) => seen.push([r.version, e.reason]));
    const v1 = s.current;
    s.update('orders_get', { mode: 'canary', percent: 5 }, 'stage 1');
    assert.equal(v1.routes.orders_get.mode, 'legacy', 'the old snapshot did not change');
    assert.equal(s.current.version, 2);
    assert.deepEqual(seen, [[2, 'stage 1']]);
    assert.equal(s.history.length, 2);
  });
  it('a group name updates its routes only', () => {
    const s = new RuleStore(makeRules());
    s.update('orders', { mode: 'shadow' });
    assert.deepEqual(['orders_get', 'orders_create', 'orders_cancel'].map((r) => s.current.routes[r].mode), ['shadow', 'shadow', 'shadow']);
    assert.equal(s.current.routes.customers_get.mode, 'legacy');
    assert.throws(() => s.update('invoices', { mode: 'new' }), RangeError);
  });
  it('rollback: percent 0, tenant pins to new removed, pins to legacy kept, shadow kept', () => {
    const s = new RuleStore(makeRules({ routes: { orders_get: { mode: 'canary', percent: 50, tenants: { stark: 'new', globex: 'legacy' }, shadowPercent: 10 } } }));
    s.rollback('orders_get', 'burn_rate');
    const r = s.current.routes.orders_get;
    assert.deepEqual([r.mode, r.percent, r.tenants], ['shadow', 0, { globex: 'legacy' }]);
    s.update('customers_get', { mode: 'new' });
    s.rollback('all');
    assert.equal(s.current.routes.customers_get.mode, 'legacy');
  });
  it('rollback: a shadowed route stays shadowed, one on legacy stays on legacy', () => {
    const s = new RuleStore(makeRules({ routes: { customers_get: { mode: 'shadow' }, orders_create: { mode: 'legacy', shadowPercent: 100 } } }));
    s.rollback('all');
    assert.equal(s.current.routes.customers_get.mode, 'shadow');
    assert.equal(s.current.routes.orders_create.mode, 'legacy');
  });
  it('the history says which rules were live when, and is bounded', () => {
    let now = 1000;
    const s = new RuleStore(makeRules(), { now: () => now });
    now = 2000;
    s.update('orders_get', { mode: 'canary', percent: 5 });
    now = 3000;
    s.rollback('orders_get');
    const liveAt = (t) => s.history.filter((h) => h.at <= t).at(-1).rules.routes.orders_get;
    assert.deepEqual([liveAt(1500).mode, liveAt(2500).percent, liveAt(3500).mode], ['legacy', 5, 'legacy']);
    for (let i = 0; i < 2 * MAX_HISTORY; i++) s.setKillSwitch(i % 2 === 0);
    assert.equal(s.history.length, MAX_HISTORY);
  });
  it('the kill switch is part of the snapshot', () => {
    const s = new RuleStore(makeRules({ routes: { orders_get: { mode: 'new' } } }));
    s.setKillSwitch(true);
    assert.equal(decide(s.current, 'orders_get', {}).backend, 'legacy');
    s.setKillSwitch(false);
    assert.equal(decide(s.current, 'orders_get', {}).backend, 'new');
  });
});
