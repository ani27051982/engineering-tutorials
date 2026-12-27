/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Planner, spreadBranches } from '../../src/planner.js';
import { SIZES } from '../../src/resources.js';
import { mapWith } from '../helpers.js';

const now = 100 * 3_600_000;
/** One round of a planner that acts at once. */
const round = (map, limits = {}, o = {}) => new Planner({ confirm: 1, copies: false, ...limits }).round(map, o.moves ?? [], { now, ...o });
const goes = ({ proposals }) => proposals.map((p) => `${p.unit} to ${p.targets.map((t) => t.server).join('+')}`);
const many = (server, n, share, gb = 1) => Object.fromEntries(Array.from({ length: n }, (_, i) => [`${server}-${i}`, [server, share, gb]]));

describe('when', () => {
  it('a server that is nearly full is left alone', () => {
    assert.deepEqual(goes(round(mapWith(many('s1', 17, 0.05)))), []);
    assert.equal(goes(round(mapWith(many('s1', 18, 0.05)))).length, 1);
  });

  it('acts only when the server is too full several times in a row', () => {
    const planner = new Planner({ confirm: 3, copies: false });
    const [full, fine] = [mapWith(many('s1', 18, 0.05)), mapWith(many('s1', 10, 0.05))];
    const seen = [full, full, fine, full, full, full].map((map) => planner.round(map, [], { now }).proposals.length);
    assert.deepEqual(seen, [0, 0, 0, 0, 0, 1]);
  });

  it('waits for the move that is already helping this server', () => {
    const map = mapWith(many('s1', 18, 0.05));
    const move = { tenant: 's1-0', source: 's1', state: 'copying', targets: [] };
    assert.deepEqual(goes(round(map, { maxMoves: 5 }, { moves: [move] })), []);
    assert.deepEqual(goes(round(map, { maxMoves: 1 }, { moves: [{ ...move, source: 's3' }] })), [], 'and only so many at once');
  });

  it('somebody who has just moved stays for a day', () => {
    const map = mapWith({ a: ['s1', 0.29], b: ['s1', 0.29], c: ['s1', 0.29] });
    const rest = { epoch: 2, movedAt: now - 3_600_000 };
    Object.assign(map.units.a, rest);
    assert.equal(round(map).proposals[0].unit, 'b');
    for (const unit of ['b', 'c']) Object.assign(map.units[unit], rest);
    assert.deepEqual(goes(round(map)), []);
  });

  it('does not change the map that it was given', () => {
    const map = mapWith(many('s1', 18, 0.05));
    const before = structuredClone(map);
    round(map, { maxMoves: 9 });
    assert.deepEqual(map, before);
  });
});

describe('who and where', () => {
  it('one big customer with little data, or several small ones', () => {
    const customers = (gb) => ({ big: ['s1', 0.2, gb], ...many('s1', 14, 0.05, 3), other: ['s2', 0.29] });
    assert.deepEqual(goes(round(mapWith(customers(10)), { maxMoves: 9 })), ['big to s2']);
    assert.equal(goes(round(mapWith(customers(60)), { maxMoves: 9 })).length, 4);
  });

  it('the fullest server that stays calm; the empty one is kept for somebody bigger', () => {
    assert.deepEqual(goes(round(mapWith({ ...many('s1', 9, 0.1), other: ['s2', 0.2], another: ['s2', 0.2] }), { maxMoves: 9 })), ['s1-0 to s2', 's1-1 to s2']);
    const [p] = round(mapWith({ ...many('s1', 9, 0.1), ...many('s2', 13, 0.05), ...many('s3', 13, 0.05) })).proposals;
    assert.deepEqual([p.targets[0].server, p.start], ['new-1', [{ server: 'new-1', zone: 'a', kind: 'shared', size: 'L' }]], 'nobody has room: a new one');
  });

  it('a customer above the line gets a server of their own, of the smallest size that stays calm', () => {
    const [p] = round(mapWith({ acme: ['s1', 0.4], ...many('s1', 10, 0.05) })).proposals;
    assert.deepEqual([p.unit, p.start[0].kind, p.start[0].size], ['acme', 'own', 'L'], '3.2 cores need 4.6');
    assert.equal(round(mapWith({ acme: ['s1', 0.33], ...many('s1', 11, 0.05) })).proposals[0].start[0].size, 'M');
  });

  it('also when the server has room: there they are held back by the limit for shared places', () => {
    const planner = new Planner({ copies: false });
    const map = mapWith({ acme: ['s1', 0.31], bolt: ['s1', 0.29], corner: ['s2', 0.5] });
    assert.deepEqual([planner.round(map, [], { now }), planner.round(map, [], { now })].map(goes), [[], ['corner to new-1']], 'the larger one first, and both only after a second look');
    assert.equal(planner.round(map, [], { now }).proposals[0].reason, 'corner needs 50% of a shared server');
    assert.deepEqual(goes(round(map, { maxMoves: 5 })), ['corner to new-1', 'acme to new-2']);
    assert.deepEqual(goes(round(map, { maxMoves: 5 }, { moves: [{ tenant: 'corner', source: 's2', state: 'copying', targets: [] }] })), ['acme to new-1']);
  });

  it('an own server that has become too small is replaced by a larger one', () => {
    const [p] = round(mapWith({ acme: ['s4', 0.45] }, { s1: ['a'], s4: ['b', 'own', 'M'] })).proposals;
    assert.deepEqual([p.unit, p.start[0].size, p.reason], ['acme', 'L', 's4 is at 90%']);
  });

  it('where nobody may have their own, somebody too big is a question for people', () => {
    const { proposals, problems } = round(mapWith({ acme: ['s1', 0.9] }), { ownFrom: Infinity });
    assert.deepEqual([proposals, problems.length], [[], 1]);
    assert.match(problems[0], /too big for a shared server/);
  });
});

describe('too big for every server', () => {
  const shares = { berlin: 0.4, paris: 0.3, rome: 0.2, oslo: 0.1 };

  it('branches are spread, the largest first', () => {
    assert.deepEqual(spreadBranches(shares, 2), { branches: { berlin: 0, paris: 1, rome: 1, oslo: 0 }, loads: [0.5, 0.5] });
  });

  it('as few parts as possible, each on a server of its own', () => {
    const [p] = round(mapWith({ acme: ['s1', 2.4] }), {}, { shares: () => shares }).proposals;
    assert.deepEqual(p.targets.map((t) => [t.unit, t.server, Math.round(t.need.cpu * 10) / 10]), [['acme/1', 'new-1', 9.6], ['acme/2', 'new-2', 9.6]]);
    assert.deepEqual([p.start.map((s) => s.size), p.branches], [['XL', 'XL'], { berlin: 0, paris: 1, rome: 1, oslo: 0 }]);
    assert.equal(new Set(p.start.map((s) => s.zone)).size, 2);
    assert.equal(round(mapWith({ acme: ['s1', 3.4] }), {}, { shares: () => shares }).proposals[0].targets.length, 3);
  });

  it('what cannot be split is said', () => {
    const problem = (share, o) => round(mapWith({ acme: ['s1', share] }), {}, o).problems[0];
    assert.match(problem(2.4, {}), /nobody knows its branches/);
    assert.match(problem(4, { shares: () => shares }), /neither does its branch berlin alone/);
    const part = mapWith({ acme: ['s1', 2.4] });
    part.tenants.acme.branches = { berlin: 0 };
    assert.match(round(part, {}, { shares: () => shares }).problems[0], /cut the customer again/);
  });
});

describe('room for the copies', () => {
  const servers = { s1: ['a'], s2: ['b'], s3: ['c'], s4: ['c', 'spare', 'XL'] };

  it('the old place stays if it can', () => {
    const map = mapWith({ ...many('s1', 9, 0.1) }, servers);
    for (const u of Object.values(map.units)) u.copy = 's3';
    const [p] = round(map, { copies: true }).proposals;
    assert.deepEqual([p.targets[0].server, p.targets[0].copy], ['s2', 's3']);
  });

  it('own servers keep theirs on the spare one, and nobody goes where their copy would be in the same zone', () => {
    const [p] = round(mapWith({ acme: ['s1', 0.4, 1, 's2'], ...many('s1', 10, 0.05) }, servers), { copies: true }).proposals;
    assert.deepEqual([p.targets[0].copy, p.start[0].zone === 'c'], ['s4', false]);
  });

  it('without room for a copy anywhere, a new place comes first, and the copy later', () => {
    const map = mapWith({ ...many('s1', 9, 0.1), ...many('s2', 23, 0.03), ...many('s3', 23, 0.03) }, { s1: ['a'], s2: ['a'], s3: ['a'] });
    for (const [name, u] of Object.entries(map.units)) if (!name.startsWith('s1-')) u.need.cpu = 8 * 0.03;
    for (const [name, u] of Object.entries(map.units)) if (name.startsWith('s1-')) u.copy = 's2';
    const [p] = round(map, { copies: true }).proposals;
    assert.deepEqual([p.targets[0].server, p.targets[0].copy], ['new-1', null]);
  });
});

describe('holes', () => {
  const close = (map, o = {}, limits = {}) => new Planner({ copies: false, ...limits }).closing(map, o.moves ?? [], { now, maxGb: 100, ...o });

  it('the server with the fewest GB is emptied into the others', () => {
    const plan = close(mapWith({ a: ['s1', 0.2, 9], b: ['s2', 0.2, 5], c: ['s2', 0.1, 1], d: ['s3', 0.3, 20] }));
    assert.deepEqual([plan.server, plan.gb, goes(plan)], ['s2', 6, ['b to s3', 'c to s3']]);
  });

  it('not if the others would not stay calm, not for too many GB, not while something moves', () => {
    assert.equal(close(mapWith({ a: ['s1', 0.6, 9], b: ['s2', 0.6, 5], c: ['s3', 0.6, 20] })), null);
    const map = mapWith({ a: ['s1', 0.2, 9], b: ['s2', 0.2, 5], d: ['s3', 0.3, 20] });
    assert.equal(close(map, { maxGb: 4 }), null);
    assert.equal(close(map, { moves: [{}] }), null);
  });

  it('copies that are kept on the server that closes get another place', () => {
    const map = mapWith({ a: ['s1', 0.2, 9, 's2'], b: ['s2', 0.1, 5, 's1'], d: ['s3', 0.3, 20, 's1'] }, { s1: ['a'], s2: ['b'], s3: ['c'], s5: ['b'] });
    const plan = close(map, {}, { copies: true });
    assert.equal(plan.server, 's5', 'nobody lives there at all');
    delete map.servers.s5;
    map.servers.s4 = { zone: 'd', kind: 'shared', size: 'L' };
    map.units.e = { ...map.units.d, server: 's4', gb: 30, tenant: 'e' };
    const { server, copies } = close(map, {}, { copies: true });
    assert.deepEqual([server, Object.keys(copies)], ['s2', ['a']]);
    assert.ok(['s3', 's4'].includes(copies.a));
    // With two servers left there is no third zone for the copies.
    const two = mapWith({ a: ['s1', 0.2, 1, 's2'], b: ['s2', 0.1, 5, 's1'] }, { s1: ['a'], s2: ['b'] });
    assert.equal(close(two, {}, { copies: true }), null);
  });
});

it('sizes grow, so the smallest one that fits is the first', () => {
  const cpus = Object.values(SIZES).map((s) => s.cpu);
  assert.deepEqual(cpus, [...cpus].sort((a, b) => a - b));
});
