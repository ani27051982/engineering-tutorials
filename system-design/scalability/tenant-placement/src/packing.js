/**
 * Bin packing in four dimensions: customers of different sizes onto as few servers as possible. Finding the best
 * answer is hard for a large number of customers, so these are rules of thumb, a lower bound that no answer can beat,
 * and an exhaustive search that tells the truth for small cases.
 *
 * An item is `{ id, need, profile? }`. With `profile` (24 numbers) the CPU is added up hour by hour.
 * @module packing
 *
 * @author Animesh Kumar Dubey
 */

import { RESOURCES, fits, fullest, none, plus } from './resources.js';

/** One open server and what is on it. */
class Bin {
  constructor(capacity) {
    this.capacity = capacity;
    this.items = [];
    this.load = none();
    this.hours = null;
  }

  /** The load with the item on top. */
  with(item) {
    const load = plus(this.load, item.need);
    if (!item.profile) return { load, hours: null };
    const hours = item.profile.map((v, h) => v + (this.hours?.[h] ?? 0));
    load.cpu = Math.max(...hours); // the busiest hour of all together, not the sum of everybody's busiest hour
    return { load, hours };
  }

  add(item, { load, hours }) {
    Object.assign(this, { load, hours });
    this.items.push(item);
  }
}

/** How full servers are planned: the same as `calm` of the planner, so that a fresh plan gives it nothing to do. */
export const PLANNED_SHARE = 0.7;

/** Which resources a rule looks at. Everything else is found out in production. */
const looksAt = (resources) => (load, capacity, share) => resources.every((r) => load[r] <= capacity[r] * share + 1e-9);

/**
 * The rules, by name. Three take one customer after the other and look for a server. The last one takes one server
 * after the other and looks for the customer who fits its free room best, in all four resources.
 */
export const RULES_OF_THUMB = Object.freeze({
  'first fit': { bigFirst: false, fullest: false },
  'best fit': { bigFirst: false, fullest: true },
  'first fit, big ones first': { bigFirst: true, fullest: false },
  'match the free room': { match: true },
});

const byCpu = (a, b) => b.need.cpu - a.need.cpu || (a.id < b.id ? -1 : 1);

/**
 * Packs items into servers of one size.
 * @param {object[]} items @param {object} capacity
 * @param {{rule?: string, share?: number, resources?: string[]}} [o] `share`: how full a server may be planned;
 *   `resources`: which ones the rule looks at, all four unless told otherwise
 * @returns {{items: object[], load: object}[]} one entry per server; the load is the true one in all four resources
 */
export function pack(items, capacity, { rule = 'match the free room', share = PLANNED_SHARE, resources = RESOURCES } = {}) {
  const how = RULES_OF_THUMB[rule];
  const room = looksAt(resources);
  for (const item of items) {
    if (!room(new Bin(capacity).with(item).load, capacity, share)) throw new Error(`${item.id} does not fit on an empty server`);
  }
  const fitting = (load) => room(load, capacity, share);
  const bins = how.match ? matching(items, capacity, share, resources, fitting) : oneByOne(items, capacity, how, fitting);
  return bins.map(({ items: on, load }) => ({ items: on, load }));
}

function oneByOne(items, capacity, { bigFirst, fullest: wantsFull }, fitting) {
  const bins = [];
  for (const item of bigFirst ? [...items].sort(byCpu) : items) {
    let best = null;
    for (const bin of bins) {
      const after = bin.with(item);
      if (!fitting(after.load)) continue;
      if (best === null || after.load.cpu > best.after.load.cpu) best = { bin, after };
      if (!wantsFull) break; // the first one that fits
    }
    if (best === null) {
      const bin = new Bin(capacity);
      bins.push(bin);
      best = { bin, after: bin.with(item) };
    }
    best.bin.add(item, best.after);
  }
  return bins;
}

/**
 * Fills one server at a time. The score is a dot product: what the customer needs times what the server still has,
 * for each resource. A server with little CPU and many connections left gets somebody who needs just that, and a
 * large customer beats a small one of the same kind.
 */
function matching(items, capacity, share, resources, fitting) {
  const left = new Set([...items].sort(byCpu));
  const bins = [];
  while (left.size > 0) {
    const bin = new Bin(capacity);
    for (;;) {
      let best = null;
      for (const item of left) {
        const score = resources.reduce((sum, r) => sum + (item.need[r] / capacity[r]) * (share - bin.load[r] / capacity[r]), 0);
        if (best !== null && score <= best.score) continue;
        const after = bin.with(item);
        if (fitting(after.load)) best = { item, after, score };
      }
      if (best === null) break;
      bin.add(best.item, best.after);
      left.delete(best.item);
    }
    bins.push(bin);
  }
  return bins;
}

/** No packing can need fewer servers than this: the sum of what is needed most, divided by what a server has. */
export function lowerBound(items, capacity, share = PLANNED_SHARE) {
  const sum = items.reduce((s, i) => plus(s, i.need), none());
  return Math.max(1, ...RESOURCES.map((r) => Math.ceil(sum[r] / (capacity[r] * share) - 1e-9)));
}

/**
 * The true optimum, by trying every way that could still be better (branch and bound). For a dozen customers.
 * @param {object[]} items @param {object} capacity
 * @returns {{servers: number, tried: number}} how many are needed, and how many ways were looked at
 */
export function optimum(items, capacity, share = PLANNED_SHARE) {
  const order = [...items].sort((a, b) => fullest(b.need, capacity).share - fullest(a.need, capacity).share);
  const bound = lowerBound(items, capacity, share);
  let best = pack(items, capacity, { share }).length;
  let tried = 0;
  const loads = [];
  const place = (i) => {
    tried++;
    if (loads.length >= best) return;
    if (i === order.length) {
      best = loads.length;
      return;
    }
    const { need } = order[i];
    for (let b = 0; b < loads.length && best > bound; b++) {
      const before = loads[b];
      const after = plus(before, need);
      if (!fits(after, capacity, share)) continue;
      loads[b] = after;
      place(i + 1);
      loads[b] = before;
    }
    // A new server last: empty servers are all alike, so one of them is enough to try.
    if (best > bound) {
      loads.push(need);
      place(i + 1);
      loads.pop();
    }
  };
  place(0);
  return { servers: best, tried };
}
