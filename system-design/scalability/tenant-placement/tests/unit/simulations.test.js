/**
 * The models behind the examples: small worlds whose answer is known.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VirtualClock } from '../../src/clock.js';
import { SIZES, monthly } from '../../src/resources.js';
import { ASSUMED, capacityPlan } from '../../src/sim/capacity.js';
import { runDay } from '../../src/sim/day.js';
import { Fleet, mapOf } from '../../src/sim/fleet.js';
import { asTheyCame, costs, describe as describeServers, oneDoublingAway, place, shareOf } from '../../src/sim/models.js';
import { NIGHT, runNight } from '../../src/sim/night.js';
import { runNoisy } from '../../src/sim/noisy.js';
import { QueueServer, Seen, customer, workOf } from '../../src/sim/queue.js';
import { afterDepartures, fromScratch, runRepack } from '../../src/sim/repack.js';
import { tryWay } from '../../src/sim/sizing.js';
import { spareForOwn, spareRoom, survivors } from '../../src/sim/spare.js';
import { WORK, makeTenants, rps } from '../../src/sim/tenants.js';
import { Random } from '../../src/clock.js';
import { shareOf as needOfShare } from '../helpers.js';

const few = makeTenants({ count: 60, cores: 8, skew: 0.6, seed: 1 });
const customerOf = (id, share, gb = 1) => ({ id, need: needOfShare(share), gb, cores: 8 * share });

describe('invented customers', () => {
  it('are the same every time, largest first, and use what was asked for', () => {
    assert.deepEqual(makeTenants({ count: 5, days: 1 }), makeTenants({ count: 5, days: 1 }));
    assert.ok(Math.abs(few.reduce((s, t) => s + t.cores, 0) - 8) < 1e-9);
    assert.ok(few.every((t, i) => i === 0 || t.cores <= few[i - 1].cores));
    assert.equal(few[0].history.length, 14 * 24);
    assert.ok(few.every((t) => Math.abs(t.hours.reduce((a, b) => a + b, 0) / 24 / t.cores - 1) < 0.05), 'the shape of a day has the mean 1');
  });

  it('live in three regions, or in one', () => {
    assert.equal(new Set(few.map((t) => t.region)).size, 3);
    assert.equal(new Set(makeTenants({ count: 60, sameZone: true, days: 1 }).map((t) => t.region)).size, 1);
  });

  it('a request is 100 ms of work, on average', () => {
    const random = new Random(4);
    const n = 20_000;
    let sum = 0;
    for (let i = 0; i < n; i++) sum += workOf(random);
    assert.ok(Math.abs(sum / n - WORK) < 2);
    assert.equal(rps(2), 20);
  });
});

describe('models', () => {
  const customers = [customerOf('t1', 0.5), customerOf('t2', 0.35), customerOf('t3', 0.3), customerOf('t4', 0.05)];

  it('the line decides who lives alone', () => {
    const kinds = (line) => place(customers, line).map((s) => `${s.kind} ${s.size}: ${s.tenants.map((t) => t.id).join(' ')}`);
    assert.deepEqual(kinds(0.35), ['shared L: t3 t4', 'own L: t1', 'own M: t2']);
    assert.deepEqual(kinds(Infinity), ['shared L: t1 t4', 'shared L: t2 t3']);
    assert.equal(kinds(0).length, 4);
    assert.equal(shareOf(customers[0]), 0.5);
  });

  it('the price of a server is shared out completely', () => {
    const servers = place(customers, 0.35);
    const all = [...costs(servers).values()].reduce((a, b) => a + b, 0);
    assert.ok(Math.abs(all - 2 * monthly('L') - monthly('M')) < 1e-9);
    const d = describeServers(servers);
    assert.deepEqual([d.servers, d.shared, d.own, d.hitWorst, d.largest], [3, 1, 2, 2, monthly('L')]);
    assert.ok(Math.abs(d.smallest - monthly('L') / 7) < 0.01, '5 of 35 parts');
  });

  it('one doubling away: only next to somebody large, on a full server', () => {
    assert.equal(oneDoublingAway(place(customers, Infinity)), 1, 't1 doubles, and t4 lives with it; t2 and t3 have room');
    assert.equal(oneDoublingAway(place(customers, 0.35)), 0);
  });

  it('the order of the sign-ups does not follow the size', () => {
    const order = asTheyCame(few).map((t) => t.id);
    assert.deepEqual([...order].sort(), few.map((t) => t.id).sort());
    assert.notDeepEqual(order, few.map((t) => t.id));
    assert.deepEqual(order, asTheyCame(few).map((t) => t.id));
  });
});

describe('queues', () => {
  it('one worker, two requests: the second one waits for the first', () => {
    const clock = new VirtualClock();
    const server = new QueueServer({ clock, workers: 1, queue: { maxQueued: 1 } });
    const ends = [];
    assert.deepEqual([1, 2, 3].map(() => server.offer('a', 100, (at) => ends.push(at))), [true, true, false]);
    clock.runSync();
    assert.deepEqual([ends, server.busyMs], [[100, 200], 200]);
  });

  it('what comes too late is a failure', () => {
    const seen = new Seen(100);
    for (const ms of [50, 80, 500]) seen.answer(ms);
    seen.refused = 1;
    assert.deepEqual(seen.row(), { sent: 4, refused: 1, refusedPct: 25, failedPct: 50, p50: 80, p95: 100, p99: 100 });
    assert.deepEqual(new Seen().row(), { sent: 0, refused: 0, refusedPct: 0, failedPct: 0, p50: 0, p95: 0, p99: 0 });
  });

  it('a customer sends as often as its rate says, also when the rate changes', () => {
    const clock = new VirtualClock();
    const at = [];
    customer({ clock, seed: 1, rate: (now) => (now < 100_000 ? 0 : now < 200_000 ? 10 : 0.5), send: () => at.push(clock.now()), until: 1_200_000 });
    clock.runSync();
    const between = (a, b) => at.filter((t) => t >= a && t < b).length;
    assert.equal(between(0, 100_000), 0);
    assert.ok(Math.abs(between(100_000, 200_000) - 1000) < 100);
    assert.ok(Math.abs(between(200_000, 1_200_000) - 500) < 70);
  });

  it('the same seed gives the same burst, and another seed the same picture', () => {
    assert.deepEqual(runNoisy('fair queue', 1), runNoisy('fair queue', 1));
    for (const seed of [2, 3]) {
      assert.ok(runNoisy('no protection', seed).quiet.p99 > 100 * runNoisy('fair queue', seed).quiet.p99);
      assert.ok(runNoisy('own server', seed).quiet.p99 < 500);
    }
  });
});

describe('placing with the real store and planner', () => {
  const servers = () => [{ id: 's1', kind: 'shared', size: 'L', tenants: [customerOf('t1', 0.5), customerOf('t2', 0.45)] }, { id: 's2', kind: 'shared', size: 'L', tenants: [customerOf('t3', 0.1)] }];

  it('a proposal becomes a move, and an empty server is closed', () => {
    const fleet = new Fleet({ clock: new VirtualClock(), servers: servers(), limits: { confirm: 1, ownFrom: Infinity } });
    const { proposals } = fleet.plan();
    assert.equal(proposals.length, 1);
    fleet.finish(fleet.begin(proposals[0]));
    assert.deepEqual([fleet.moves, fleet.gb, Object.keys(fleet.store.map.servers).length], [1, 1, 2]);
    const last = fleet.begin({ start: [{ server: 'new-1', zone: 'a', kind: 'own', size: 'M' }], unit: 't1', targets: [{ unit: 't1', server: 'new-1', copy: null, need: needOfShare(0.3), gb: 1 }], branches: null });
    fleet.finish(last);
    assert.equal(fleet.store.map.units.t1.server, 's3');
    assert.equal(fleet.store.map.servers.s3.size, 'M');
  });

  it('the map of a placement', () => {
    const map = mapOf(servers());
    assert.deepEqual([map.units.t3.server, map.servers.s2.zone], ['s2', 'b']);
  });

  it('the day: everybody who sends is counted, and moves happen only with a planner', () => {
    const [off, on] = [false, true].map((planner) => runDay(few, 'mixed', { planner }));
    assert.equal(off.requests, off.small.sent + off.medium.sent + off.large.sent);
    assert.deepEqual([off.moves, off.serversAtEnd], [0, off.serversAtStart]);
    assert.equal(on.requests, off.requests, 'the same day');
    assert.ok(on.busiestPct <= off.busiestPct);
  });

  it('the night: a customer who fits is moved as a whole', () => {
    const [big, ...others] = few;
    const quiet = { ...big, cores: 0.4, need: needOfShare(0.1), gb: 6 };
    const r = runNight([quiet, ...others], 'mixed');
    assert.deepEqual([r.events.at(-1).event, r.places.length], ['switched', 1]);
    assert.ok(r.phases.every((p) => p.small.failedPct === 0));
    assert.equal(r.minutes.length, NIGHT.minutes);
  });
});

describe('repacking', () => {
  it('a new plan keeps the servers of those who can stay', () => {
    const servers = [{ id: 's1', tenants: [customerOf('t1', 0.4, 10)] }, { id: 's2', tenants: [customerOf('t2', 0.3, 3)] }];
    assert.deepEqual(fromScratch(servers), { servers: 1, moves: 1, gb: 3, allGb: 13 });
  });

  it('nobody has left: nothing to close', () => {
    const servers = afterDepartures(few, 0);
    assert.equal(servers.flatMap((s) => s.tenants).length, few.length);
    assert.equal(afterDepartures(few, 1).flatMap((s) => s.tenants).length, 0);
    const r = runRepack(few, 0.5);
    assert.ok(r.steps.every((s, i) => s.servers === r.servers - i - 1));
  });
});

it('the average as a size is too small, the peak wastes', () => {
  const [average, peak] = ['average', 'peak'].map((way) => tryWay(few.filter((t) => shareOf(t) < 0.3), way));
  assert.ok(average.servers < peak.servers && average.worstPct > peak.worstPct);
});

describe('spare room', () => {
  it('spread copies need less than partners, and nobody is left without a place', () => {
    const [none, partner, spread] = spareRoom(few);
    assert.ok(none.servers < spread.servers && spread.servers <= partner.servers);
    assert.ok(none.homeless > 0 && partner.homeless + spread.homeless === 0);
    assert.ok(Math.max(partner.fullestSurvivorPct, spread.fullestSurvivorPct) <= 90);
  });

  it('own servers share two spare ones of the largest size', () => {
    const own = ['S', 'XL', 'M'].map((size) => ({ kind: 'own', size }));
    const cost = monthly('S') + monthly('M') + monthly('XL');
    assert.deepEqual(spareForOwn([...own, { kind: 'shared', size: 'L' }]), { own: 3, monthly: cost, twins: { servers: 3, monthly: cost }, pool: { servers: 2, size: 'XL', monthly: 2 * monthly('XL') } });
  });

  it('above 100% requests fail', () => {
    const [half, over] = survivors([0.5, 1.3]);
    assert.deepEqual([half.failedPct, over.failedPct > 20], [0, true]);
  });
});

it('the capacity plan grows with the customers, apart from the number of gateways per customer', () => {
  const { plans: [one, ten] } = capacityPlan(few);
  for (const key of ['customers', 'sharedServers', 'monthly', 'tablesInAllWithSchemas']) assert.equal(ten[key], 10 * one[key], key);
  assert.equal(one.connectionsPerServer, one.gateways * ASSUMED.poolPerGateway);
  assert.equal(Object.keys(SIZES).length, 4);
});
