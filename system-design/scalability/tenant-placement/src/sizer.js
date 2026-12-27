/**
 * From measured hours to the size that is planned for. CPU is asked for in bursts, and when it is short for a while,
 * requests wait: a high percentile is enough. Memory, disk and connections are not like that. A database with 95% of
 * the memory it needs does not run 5% slower, and a disk that is full one hour a month stops everything in that hour:
 * there the highest value counts.
 * @module sizer
 *
 * @author Animesh Kumar Dubey
 */

import { larger } from './resources.js';

/**
 * The value below which a share `p` of the list lies (nearest rank).
 * @param {number[]} values @param {number} p 0 to 1
 */
export function percentile(values, p) {
  if (values.length === 0) return 0;
  const sorted = Float64Array.from(values).sort();
  return sorted[Math.max(0, Math.ceil(p * sorted.length) - 1)];
}

/** @param {number[]} values */
export const mean = (values) => (values.length === 0 ? 0 : values.reduce((a, b) => a + b, 0) / values.length);

/**
 * @typedef {object} SizingRules
 * @property {number} percentile of the hours, for CPU
 * @property {number} perHour the same for one hour of the day; with 14 days, 0.9 leaves out the worst of them
 * @property {number} headroom factor on top, for what was not measured: next month, a campaign
 */

/** What this lesson plans with. */
export const RULES = Object.freeze({ percentile: 0.95, perHour: 0.9, headroom: 1.2 });

/**
 * One vector for a unit, from its hours.
 * @param {object[]} hours @param {SizingRules} [rules]
 */
export function sizeOf(hours, { percentile: p, headroom } = RULES) {
  const top = (resource) => Math.max(0, ...hours.map((h) => h[resource]));
  return {
    cpu: percentile(hours.map((h) => h.cpu), p) * headroom,
    memory: top('memory') * headroom, disk: top('disk') * headroom, connections: Math.ceil(top('connections') * headroom),
  };
}

/**
 * CPU for each hour of the day: 24 numbers, each a percentile over the days. Two customers whose busy hours differ
 * fit on one server although the sum of their peaks does not.
 * @param {number[]} cpuHours one value per hour, beginning at midnight @param {SizingRules} [rules]
 */
export function profileOf(cpuHours, { perHour, headroom } = RULES) {
  return Array.from({ length: 24 }, (_, h) => percentile(cpuHours.filter((_v, i) => i % 24 === h), perHour) * headroom);
}

/** With fewer hours than this, a customer has not shown all of a day yet, and nothing is booked smaller. */
const A_DAY = 24;

/**
 * What to book for a unit now. Two weeks of history answer slowly: after a night of ten times the work, a 95th
 * percentile over 336 hours has not moved at all. So the last minutes may raise the CPU, and only the long look may
 * lower it.
 * @param {{hours: object[], recentCpu: number, booked: object}} seen @param {SizingRules} [rules]
 */
export function needOf({ hours, recentCpu, booked }, rules = RULES) {
  const long = sizeOf(hours, rules);
  const cpu = Math.max(long.cpu, recentCpu * rules.headroom);
  return hours.length >= A_DAY ? { ...long, cpu } : larger(booked, { ...long, cpu });
}
