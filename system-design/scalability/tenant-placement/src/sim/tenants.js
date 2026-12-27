/**
 * A thousand invented customers with the two properties that make placement hard: a few of them are much larger than
 * all others, and each has busy and quiet hours. Seeded, so they are the same people on every run.
 * @module sim/tenants
 *
 * @author Animesh Kumar Dubey
 */

import { Random } from '../clock.js';
import { RULES, profileOf, sizeOf } from '../sizer.js';

/** Hours that a region is behind UTC, and its share of the customers. */
export const REGIONS = Object.freeze([{ name: 'Europe', shift: 0, share: 0.4 }, { name: 'America', shift: 6, share: 0.35 }, { name: 'Asia', shift: 17, share: 0.25 }]);

/** Load of an office over its own day, as factors. */
const OFFICE = [0.05, 0.05, 0.05, 0.05, 0.05, 0.1, 0.3, 0.8, 1.6, 2.2, 2.4, 2.3, 1.7, 2.2, 2.4, 2.3, 2, 1.4, 0.7, 0.5, 0.4, 0.3, 0.2, 0.1];
/** Somebody who sends all invoices at night. */
const NIGHTLY = [2, 4.5, 4.5, 4, 2, 0.8, 0.5, ...Array(17).fill(0.33)];
/** A web shop that sells all day. */
const FLAT = Array(24).fill(1);

const CPU_MS = 100; // work of one request in the simulations: an invoice as a PDF

/** Requests a second for a number of cores. */
export const rps = (cores) => (cores * 1000) / CPU_MS;

/** Mean work of a request in the simulations, in ms. */
export const WORK = CPU_MS;

/**
 * @typedef {object} Tenant
 * @property {string} id largest first: t1 is the largest
 * @property {number} cores mean over the day
 * @property {number[]} hours cores in each hour of a day, UTC
 * @property {number[]} history cores in each hour of the last two weeks
 * @property {object} need what is planned for, as a vector
 * @property {number[]} profile what is planned for, hour by hour
 * @property {number} gb
 */

/**
 * @param {{count?: number, cores?: number, skew?: number, seed?: number, sameZone?: boolean, days?: number}} [o] `cores`: all together, mean
 * @returns {Tenant[]}
 */
export function makeTenants({ count = 1000, cores = 26, skew = 0.78, seed = 2027, sameZone = false, days = 14 } = {}) {
  const random = new Random(seed);
  const weights = Array.from({ length: count }, (_, i) => (i + 1) ** -skew * Math.exp(0.25 * random.normal()));
  weights.sort((a, b) => b - a);
  const sum = weights.reduce((a, b) => a + b, 0);
  return weights.map((w, i) => {
    const mean = (w / sum) * cores;
    const u = random.next();
    const region = sameZone ? REGIONS[0] : REGIONS.find((r, k) => u < REGIONS.slice(0, k + 1).reduce((s, x) => s + x.share, 0));
    const kind = random.next();
    // The largest customers are offices: a flat one of that size would be easy.
    const shape = i < 20 || kind < 0.8 ? OFFICE : kind < 0.9 ? NIGHTLY : FLAT;
    const hours = Array.from({ length: 24 }, (_, h) => mean * shape[(h - region.shift + 24) % 24]);
    const history = Array.from({ length: days * 24 }, (_, h) => {
      const weekend = Math.floor(h / 24) % 7 >= 5 && shape === OFFICE ? 0.2 : 1;
      const spike = random.chance(0.004) ? 1.8 : 1; // a campaign, a rerun
      return hours[h % 24] * weekend * spike * Math.exp(0.15 * random.normal());
    });
    const memory = 0.05 + mean * 3 * Math.exp(0.3 * random.normal());
    const disk = 0.5 + mean * 60 * Math.exp(0.6 * random.normal());
    // One in twelve has connected everything to everything, and holds connections that do nothing.
    const connections = Math.ceil(1 + mean * 20 + (random.chance(1 / 12) ? 10 + random.int(30) : 0));
    const levels = history.map((cpu) => ({ cpu, memory, disk, connections }));
    return { id: `t${i + 1}`, region: region.name, cores: mean, hours, history, need: sizeOf(levels, RULES), profile: profileOf(history, RULES), levels: { memory, disk, connections }, gb: disk };
  });
}
