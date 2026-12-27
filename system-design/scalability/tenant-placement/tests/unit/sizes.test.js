/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Random } from '../../src/clock.js';
import { RULES_OF_THUMB, lowerBound, optimum, pack } from '../../src/packing.js';
import { RESOURCES, SIZES, fits, fullest, larger, monthly, none, plus, smallestSize, times } from '../../src/resources.js';
import { mean, needOf, percentile, profileOf, sizeOf } from '../../src/sizer.js';
import { HOURS_KEPT, UsageMeter } from '../../src/usage.js';

const vector = (cpu, memory = 0, disk = 0, connections = 0) => ({ cpu, memory, disk, connections });
const TEN = vector(10, 10, 10, 10);
const item = (id, ...v) => ({ id, need: vector(...v) });

describe('resources', () => {
  it('arithmetic', () => {
    assert.deepEqual(plus(vector(1, 2, 3, 4), vector(1, 1, 1, 1), -1), vector(0, 1, 2, 3));
    assert.deepEqual([times(TEN, 0.5), larger(vector(1, 5), vector(2, 3)), none()], [vector(5, 5, 5, 5), vector(2, 5), vector(0)]);
    assert.deepEqual(fullest(vector(1, 2, 9, 3), TEN), { resource: 'disk', share: 0.9 });
    assert.deepEqual([fits(vector(7), TEN, 0.7), fits(vector(7.1), TEN, 0.7), fits(vector(1, 1, 1, 11), TEN)], [true, false, false]);
  });

  it('the smallest size, and what it costs', () => {
    assert.deepEqual([smallestSize(vector(1)), smallestSize(vector(1, 9)), smallestSize(vector(6), 0.7), smallestSize(vector(99))], ['S', 'M', 'XL', null]);
    assert.equal(monthly('S'), SIZES.S.price + 40);
  });
});

describe('packing', () => {
  it('first fit fills the first server with room, best fit the fullest one', () => {
    const items = [item('a', 6), item('b', 7), item('c', 3)];
    const on = (rule) => pack(items, TEN, { rule, share: 1 }).map((b) => b.items.map((i) => i.id).join(''));
    assert.deepEqual([on('first fit'), on('best fit')], [['ac', 'b'], ['a', 'bc']]);
  });

  it('big ones first avoids the classic mistake', () => {
    const items = [3, 3, 3, 7, 7, 7].map((n, i) => item(`i${i}`, n));
    assert.equal(pack(items, TEN, { rule: 'first fit', share: 1 }).length, 4);
    assert.equal(pack(items, TEN, { rule: 'first fit, big ones first', share: 1 }).length, 3);
  });

  it('matching puts customers together who need different things', () => {
    const items = [...Array(4)].flatMap((_, i) => [item(`cpu${i}`, 5, 0.1), item(`mem${i}`, 0.1, 5)]);
    const bins = pack(items, TEN, { share: 1.02 });
    assert.equal(bins.length, 2);
    assert.ok(bins.every((b) => b.load.cpu > 10 && b.load.memory > 10));
  });

  it('a rule that looks at one resource says nothing about the others', () => {
    const items = Array.from({ length: 5 }, (_, i) => item(`i${i}`, 1, 0, 0, 5));
    const [bin] = pack(items, TEN, { resources: ['cpu'], share: 1 });
    assert.deepEqual([bin.items.length, bin.load.connections], [5, 25]);
    assert.equal(pack(items, TEN, { share: 1 }).length, 3);
  });

  it('with profiles, the busiest hour of all together counts', () => {
    const day = (from) => Array.from({ length: 24 }, (_, h) => (h >= from && h < from + 8 ? 8 : 1));
    const items = [0, 8, 16].map((from) => ({ id: `z${from}`, need: vector(8), profile: day(from) }));
    const [one, ...more] = pack(items, TEN, { rule: 'first fit', share: 1 });
    assert.deepEqual([one.load.cpu, more.length], [10, 0]);
  });

  it('what does not fit on an empty server is an error, not an endless loop', () => {
    for (const rule of Object.keys(RULES_OF_THUMB)) assert.throws(() => pack([item('big', 8)], TEN, { rule }), /big does not fit/);
  });

  it('random cases: everybody has one place, no server is above its limit, and the order is bound <= optimum <= rule', () => {
    const random = new Random(12);
    let better = 0;
    for (let c = 0; c < 40; c++) {
      const items = Array.from({ length: 9 }, (_, i) => item(`i${i}`, ...RESOURCES.map(() => 0.5 + random.int(5))));
      const best = optimum(items, TEN, 1);
      assert.ok(lowerBound(items, TEN, 1) <= best.servers);
      for (const rule of Object.keys(RULES_OF_THUMB)) {
        const bins = pack(items, TEN, { rule, share: 1 });
        assert.deepEqual(bins.flatMap((b) => b.items.map((i) => i.id)).sort(), items.map((i) => i.id));
        for (const b of bins) assert.ok(fits(b.load, TEN) && fits(b.items.reduce((s, i) => plus(s, i.need), none()), b.load));
        assert.ok(bins.length >= best.servers);
        if (bins.length > best.servers) better++;
      }
    }
    assert.ok(better > 0, 'the search does find something that the rules miss');
  });

  it('the exhaustive search agrees with a slower one that cuts nothing off', () => {
    const slow = (items, loads = []) => {
      if (items.length === 0) return loads.length;
      const [first, ...rest] = items;
      const ways = loads.map((l, i) => [plus(l, first.need), i]).filter(([l]) => fits(l, TEN)).map(([l, i]) => slow(rest, loads.with(i, l)));
      return Math.min(...ways, slow(rest, [...loads, first.need]));
    };
    const random = new Random(5);
    for (let c = 0; c < 15; c++) {
      const items = Array.from({ length: 6 }, (_, i) => item(`i${i}`, 1 + random.int(8), 1 + random.int(8)));
      assert.equal(optimum(items, TEN, 1).servers, slow(items));
    }
  });
});

describe('sizes', () => {
  it('percentiles by nearest rank', () => {
    const list = [5, 1, 4, 2, 3];
    assert.deepEqual([0, 0.2, 0.5, 0.95, 1].map((p) => percentile(list, p)), [1, 1, 3, 5, 5]);
    assert.deepEqual([percentile([], 0.5), mean([]), mean([1, 3])], [0, 0, 2]);
    assert.deepEqual(list, [5, 1, 4, 2, 3], 'the list stays as it is');
  });

  it('a percentile for CPU, the highest value for what cannot wait', () => {
    const hours = Array.from({ length: 100 }, (_, i) => vector(i === 0 ? 50 : 1, i === 0 ? 50 : 1, 2, i === 0 ? 50 : 1));
    assert.deepEqual(sizeOf(hours, { percentile: 0.95, headroom: 2 }), vector(2, 100, 4, 100));
    assert.deepEqual(sizeOf([]), vector(0));
  });

  it('a profile has one number for each hour of the day', () => {
    const hours = Array.from({ length: 10 * 24 }, (_, i) => (i % 24 === 9 ? 5 : 1) * (i < 24 ? 100 : 1)); // the first day was mad
    const profile = profileOf(hours, { perHour: 0.9, headroom: 1 });
    assert.deepEqual([profile.length, profile[9], profile[10]], [24, 5, 1]);
  });

  it('the last minutes raise the CPU at once, and a day of history is needed to lower anything', () => {
    const rules = { percentile: 0.95, headroom: 1 };
    const calm = Array(48).fill(vector(1, 1, 1, 1));
    assert.equal(needOf({ hours: calm, recentCpu: 7, booked: vector(3, 3, 3, 3) }, rules).cpu, 7);
    assert.deepEqual(needOf({ hours: calm, recentCpu: 0, booked: vector(3, 3, 3, 3) }, rules), vector(1, 1, 1, 1));
    assert.deepEqual(needOf({ hours: calm.slice(0, 23), recentCpu: 0, booked: vector(3, 0, 3, 3) }, rules), vector(3, 1, 3, 3));
  });
});

describe('the meter', () => {
  const HOUR = 3_600_000;

  it('adds up work, keeps the highest level, and counts quiet hours as quiet', () => {
    const m = new UsageMeter();
    m.request('a', { cpuMs: HOUR / 2 }, 0);
    m.request('a', { cpuMs: HOUR / 4 }, 10);
    m.level('a', { memory: 5, disk: 6, connections: 7 }, 10);
    m.level('a', { memory: 4, disk: 7, connections: 3 }, 20);
    m.request('a', { cpuMs: HOUR }, 2 * HOUR);
    assert.deepEqual(m.hours('a', 3 * HOUR), [vector(0.75, 5, 7, 7), vector(0, 5, 7, 0), vector(1, 5, 7, 0), vector(0, 5, 7, 0)]);
    assert.deepEqual([m.hours('nobody', HOUR), m.recentCpu('nobody', HOUR), m.branchShares('nobody', HOUR)], [[], 0, {}]);
  });

  it('refused requests count as wanted work', () => {
    const m = new UsageMeter();
    for (let i = 0; i < 10; i++) m.request('a', { cpuMs: 60 }, 0);
    for (let i = 0; i < 30; i++) m.refused('a', 0);
    m.refused('a', 0, 0.5);
    assert.equal(m.recentCpu('a', 60_000, 1), (600 * 4.05) / 60_000);
    m.refused('b', 0); // nothing is known about the work of b
    assert.equal(m.recentCpu('b', 60_000), 0);
  });

  it('the quick look takes whole minutes, and not the one that is running', () => {
    const m = new UsageMeter();
    m.request('a', { cpuMs: 60_000 }, 0);
    m.request('a', { cpuMs: 99_000 }, 3 * 60_000 + 1);
    assert.equal(m.recentCpu('a', 3 * 60_000 + 2), 1 / 3);
    assert.equal(m.recentCpu('a', 30 * 60_000), 0);
  });

  it('branches of the last day', () => {
    const m = new UsageMeter();
    m.request('a', { cpuMs: 1, branch: 'old' }, 0);
    m.request('a', { cpuMs: 30, branch: 'rome' }, 25 * HOUR);
    m.request('a', { cpuMs: 10, branch: 'berlin' }, 26 * HOUR);
    m.request('a', { cpuMs: 99 }, 26 * HOUR);
    assert.deepEqual(m.branchShares('a', 26 * HOUR), { berlin: 0.25, rome: 0.75 });
  });

  it('forgets old hours, and customers who have left', () => {
    const m = new UsageMeter();
    for (let h = 0; h < HOURS_KEPT + 50; h++) m.request('a', { cpuMs: 1 }, h * HOUR);
    assert.equal(m.hours('a', (HOURS_KEPT + 49) * HOUR).length, HOURS_KEPT);
    m.forget('a');
    assert.deepEqual(m.hours('a', 0), []);
  });
});
