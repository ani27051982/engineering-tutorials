/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VirtualClock } from '../../src/clock.js';
import { MapStore } from '../../src/map-store.js';
import { Ledger, routerCopy, unitOf, whyNot } from '../../src/placement-map.js';
import { mapWith, refused, shareOf } from '../helpers.js';

const routed = (customers) => routerCopy(mapWith(customers));

describe('the map of a router', () => {
  it('holds places and nothing about sizes', () => {
    const map = routed({ acme: ['s1', 0.2] });
    assert.deepEqual(map, { version: 1, tenants: { acme: { plan: 'starter', units: ['acme'], branches: null } }, units: { acme: { server: 's1', epoch: 1, own: false } }, servers: ['s1', 's2', 's3'] });
  });

  it('finds the unit of a branch, also of one that has opened since the split', () => {
    assert.equal(unitOf({ units: ['acme'], branches: null }, 'berlin'), 'acme');
    const cut = { units: ['acme/1', 'acme/2'], branches: { berlin: 1, constructor: 0 } };
    assert.deepEqual([unitOf(cut, 'berlin'), unitOf(cut, 'constructor')], ['acme/2', 'acme/1']);
    const found = ['oslo', 'lima', 'rome', 'kiev', 'tostring'].map((b) => unitOf(cut, b));
    assert.deepEqual(new Set(found), new Set(cut.units));
    assert.deepEqual(found, ['oslo', 'lima', 'rome', 'kiev', 'tostring'].map((b) => unitOf(cut, b)));
  });

  it('refuses maps that would send customers nowhere', () => {
    const now = routed({ a: ['s1', 0.1], b: ['s1', 0.1], c: ['s2', 0.1] });
    const next = (change) => {
      const map = structuredClone({ ...now, version: 2 });
      change(map);
      return whyNot(map, now);
    };
    assert.equal(next(() => {}), null);
    assert.equal(whyNot(now, null), null);
    assert.equal(whyNot(null, now), 'not a map');
    assert.equal(whyNot({ version: 5 }, now), 'not a map');
    assert.equal(whyNot(now, now), 'not newer');
    assert.equal(next((m) => (m.tenants = {})), 'more than half of the customers are gone');
    assert.equal(next((m) => (m.tenants.a.units = [])), 'a has no place');
    assert.equal(next((m) => delete m.units.b), 'b has no place');
    assert.equal(next((m) => (m.units.c.server = 's9')), 'c is on an unknown server');
  });
});

describe('what is booked', () => {
  it('the reserve is for the worst single death, not for all of them together', () => {
    const map = mapWith({ a: ['s1', 0.2, 1, 's3'], b: ['s1', 0.1, 1, 's3'], c: ['s2', 0.25, 1, 's3'], d: ['s3', 0.3] });
    const l = new Ledger(map);
    assert.ok(Math.abs(l.reserve('s3').cpu - 8 * 0.3) < 1e-9, 's1 dies: 0.2 + 0.1; s2 dies: 0.25');
    assert.ok(Math.abs(l.booked('s3').cpu - 8 * 0.6) < 1e-9);
    assert.deepEqual([l.reserve('s1').cpu, l.booked('s2').cpu], [0, 2]);
  });

  it('counts the targets of moves before the switch, and not twice after it', () => {
    const map = mapWith({ a: ['s1', 0.2] });
    const move = { state: 'copying', targets: [{ server: 's2', copy: null, need: shareOf(0.2) }] };
    assert.ok(new Ledger(map, [move]).load.get('s2').cpu > 1.5);
    assert.equal(new Ledger(map, [{ ...move, state: 'switched' }]).load.get('s2').cpu, 0);
  });

  it('a place needs room, and its copy another server in another zone', () => {
    const map = mapWith({ a: ['s1', 0.6], b: ['s2', 0.5] }, { s1: ['a'], s2: ['b'], s3: ['a'], s4: ['c'] });
    const l = new Ledger(map);
    const ok = (server, copy, share, limit) => l.allows(server, copy, shareOf(share), limit);
    assert.deepEqual([ok('s1', null, 0.4), ok('s1', null, 0.41), ok('s1', null, 0.2, 0.7)], [true, false, false]);
    assert.deepEqual([ok('s1', 's1', 0.1), ok('s1', 's3', 0.1), ok('s1', 's2', 0.1), ok('s4', 's2', 0.51)], [false, false, true, false]);
  });

  it('the best copy is where the room is kept already', () => {
    const map = mapWith({ a: ['s1', 0.3, 1, 's3'], b: ['s2', 0.1] }, { s1: ['a'], s2: ['b'], s3: ['c'], s4: ['c'] });
    const l = new Ledger(map);
    assert.equal(l.bestCopy('s2', shareOf(0.3), ['s1', 's3', 's4']), 's3', 's3 keeps 0.3 for the death of s1, and s1 and s2 do not die together');
    assert.equal(l.bestCopy('s2', shareOf(0.3), ['s2']), null);
    assert.equal(l.bestCopy('s1', shareOf(0.1), ['s2', 's4']), 's4', 'equal growth: the emptier one');
  });
});

/** A store with a clock that the test moves. */
function store(customers = { acme: ['s1', 0.3, 5, 's2'], bolt: ['s1', 0.2] }, servers = undefined) {
  const timers = new VirtualClock();
  const commits = [];
  return { timers, commits, store: new MapStore({ timers, leaseMs: 1000, map: mapWith(customers, servers), onCommit: (map) => commits.push(map.version) }) };
}
const target = (unit, server, share, copy = null) => ({ unit, server, copy, need: shareOf(share), gb: 1 });

describe('the store', () => {
  it('servers come and go, but not while somebody needs them', async () => {
    const { store: s, commits } = store();
    s.addServer('s4', { zone: 'a', kind: 'own', size: 'M' });
    await refused('exists', () => s.addServer('s4', { zone: 'a', kind: 'own', size: 'M' }));
    await refused('size', () => s.addServer('s5', { zone: 'a', kind: 'own', size: 'toString' }));
    await refused('in_use', () => s.removeServer('s1'));
    await refused('in_use', () => s.removeServer('s2')); // a copy of acme
    s.openMove({ unit: 'bolt', targets: [target('bolt', 's4', 0.2)] }, s.map.version);
    await refused('in_use', () => s.removeServer('s4')); // on its way
    s.removeServer('s3');
    assert.deepEqual(Object.keys(s.map.servers), ['s1', 's2', 's4']);
    assert.deepEqual(commits, [2, 3, 4]);
  });

  it('customers need a name, a place and room', async () => {
    const { store: s } = store();
    const o = { plan: 'starter', server: 's1', need: shareOf(0.4), gb: 1 };
    s.addTenant('corner', { ...o, copy: 's2' });
    await refused('exists', () => s.addTenant('corner', o));
    await refused('name', () => s.addTenant('a/1', o));
    await refused('no_server', () => s.addTenant('dune', { ...o, server: 's9' }));
    await refused('no_server', () => s.addTenant('dune', { ...o, copy: 's9' }));
    await refused('no_room', () => s.addTenant('dune', o));
    await refused('stale', () => s.addTenant('dune', { ...o, server: 's3' }, 1));
    s.removeTenant('corner');
    await refused('unknown', () => s.removeTenant('corner'));
    assert.equal(s.map.units.corner, undefined);
  });

  it('a name that every object knows is a name like any other', async () => {
    const { store: s } = store();
    const o = { plan: 'starter', server: 's1', need: shareOf(0.1), gb: 1 };
    await refused('unknown', () => s.removeTenant('constructor'));
    await refused('unknown', () => s.openMove({ unit: 'constructor', targets: [target('constructor', 's3', 0.1)] }, s.map.version));
    for (const place of [{ server: 'constructor' }, { copy: 'constructor' }]) await refused('no_server', () => s.addTenant('dune', { ...o, ...place }));
    s.book({ constructor: { need: shareOf(1), gb: 1 } });
    s.addTenant('constructor', o);
    s.addServer('constructor', { zone: 'a', kind: 'shared', size: 'L' });
    assert.deepEqual([s.map.units.constructor.server, s.map.servers.constructor.zone], ['s1', 'a']);
  });

  it('growth is written down even if it is too much; a copy cannot go where there is no room', async () => {
    const { store: s } = store();
    s.book({ acme: { need: shareOf(0.95), gb: 9 }, nobody: { need: shareOf(1), gb: 1 } });
    assert.equal(s.map.units.acme.gb, 9);
    await refused('no_room', () => s.setCopies({ acme: 's3' }, s.map.version)); // s1 itself is too full
    s.book({ acme: { need: shareOf(0.3), gb: 9 } });
    s.setCopies({ acme: 's3' }, s.map.version);
    assert.equal(s.map.units.acme.copy, 's3');
    await refused('no_room', () => s.setCopies({ acme: 's1' }, s.map.version));
  });

  it('reading gives a copy, and a store that is down gives nothing', async () => {
    const { store: s } = store();
    s.read().units.acme.server = 's3';
    assert.equal(s.map.units.acme.server, 's1');
    s.down = true;
    await refused('store_down', () => s.read());
    await refused('store_down', () => s.book({}));
  });
});

describe('moves in the store', () => {
  it('one after the other: open, claim, switch, done', async () => {
    const { store: s, timers } = store();
    const { id, version } = s.openMove({ unit: 'acme', targets: [target('acme', 's3', 0.3, 's2')], reason: 'full' }, 1);
    assert.deepEqual([id, version, s.map.version], [1, 2, 2]);
    const { term } = s.claim(id);
    await refused('busy', () => s.claim(id));
    await refused('state', () => s.switch(id, term));
    await refused('state', () => s.advance(id, term, 'done'));
    s.advance(id, term, 'switching');
    assert.equal(s.switch(id, term), 2);
    assert.deepEqual([s.map.units.acme.server, s.map.units.acme.epoch, s.map.version], ['s3', 2, 3]);
    await refused('too_late', () => s.callOff(id, term, 'changed my mind'));
    timers.runSync(1000);
    assert.equal(s.claim(id).term, 2, 'the lease is over');
    await refused('taken_over', () => s.advance(id, term, 'done'));
    s.advance(id, 2, 'done');
    timers.runSync(9000);
    await refused('finished', () => s.claim(id));
    assert.deepEqual(s.openMoves(), []);
  });

  it('called off is called off', async () => {
    const { store: s } = store();
    const { id } = s.openMove({ unit: 'acme', targets: [target('acme', 's3', 0.3)] }, 1);
    const { term } = s.claim(id);
    s.advance(id, term, 'switching');
    s.callOff(id, term, 'the target is down');
    s.callOff(id, term, 'again');
    await refused('state', () => s.switch(id, term));
    s.advance(id, term, 'called_off');
    assert.deepEqual([s.map.units.acme.server, s.moves.get(id).why], ['s1', 'the target is down']);
  });

  it('what cannot be opened', async () => {
    const { store: s } = store();
    const open = (unit, t, version = s.map.version) => s.openMove({ unit, targets: [t] }, version);
    await refused('unknown', () => open('nobody', target('nobody', 's3', 0.1)));
    await refused('same_server', () => open('acme', target('acme', 's1', 0.3)));
    await refused('stale', () => open('acme', target('acme', 's3', 0.3), 0));
    await refused('no_room', () => open('acme', target('acme', 's3', 0.3, 's3')));
    open('acme', target('acme', 's3', 0.3));
    await refused('moving', () => open('acme', target('acme', 's2', 0.3)));
    await refused('moving', () => s.removeTenant('acme'));
    await refused('unknown', () => s.claim(77));
  });

  it('a split replaces one unit by several', () => {
    const { store: s } = store();
    const { id } = s.openMove({ unit: 'acme', targets: [target('acme/1', 's2', 0.2), target('acme/2', 's3', 0.1)], branches: { berlin: 0, rome: 1 } }, 1);
    const { term, targets } = s.claim(id);
    assert.deepEqual(targets.map((t) => t.own), [false, false]);
    s.advance(id, term, 'switching');
    s.switch(id, term);
    assert.deepEqual(s.map.tenants.acme, { plan: 'starter', units: ['acme/1', 'acme/2'], branches: { berlin: 0, rome: 1 } });
    assert.deepEqual([s.map.units.acme, s.map.units['acme/2'].tenant, s.map.units['acme/2'].epoch], [undefined, 'acme', 2]);
  });
});
