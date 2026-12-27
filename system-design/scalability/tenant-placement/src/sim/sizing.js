/**
 * What size to plan for? The same customers are packed by four different numbers, and then every server is compared
 * with what its customers really used in each of the last 336 hours.
 * @module sim/sizing
 *
 * @author Animesh Kumar Dubey
 */

import { pack } from '../packing.js';
import { SIZES } from '../resources.js';
import { RULES, mean, percentile } from '../sizer.js';

/** The number that stands for a customer's CPU, and the 24 numbers of the last way. */
export const WAYS = Object.freeze({
  average: (t) => ({ cpu: mean(t.history) * RULES.headroom }),
  '95th percentile': (t) => ({ cpu: percentile(t.history, RULES.percentile) * RULES.headroom }),
  peak: (t) => ({ cpu: Math.max(...t.history) * RULES.headroom }),
  'profile, hour by hour': (t) => ({ cpu: Math.max(...t.profile), profile: t.profile }),
});

/**
 * Packs by CPU alone, so that nothing hides the effect, and counts the hours in which a server was asked for more
 * than it has.
 * @param {import('./tenants.js').Tenant[]} tenants @param {string} way a key of WAYS
 */
export function tryWay(tenants, way) {
  const capacity = SIZES.L;
  const byId = new Map(tenants.map((t) => [t.id, t]));
  const items = tenants.map((t) => {
    const { cpu, profile } = WAYS[way](t);
    return { id: t.id, need: { ...t.need, cpu }, profile };
  });
  const bins = pack(items, capacity, { rule: 'first fit, big ones first', resources: ['cpu'] });
  let over = 0;
  let worst = 0;
  const hours = tenants[0].history.length;
  for (const bin of bins) {
    for (let h = 0; h < hours; h++) {
      const used = bin.items.reduce((sum, i) => sum + byId.get(i.id).history[h], 0) / capacity.cpu;
      if (used > 1) over++;
      worst = Math.max(worst, used);
    }
  }
  const use = tenants.reduce((sum, t) => sum + mean(t.history), 0) / (bins.length * capacity.cpu);
  return { way, servers: bins.length, hoursOver: over, worstPct: Math.round(worst * 100), usePct: Math.round(use * 1000) / 10 };
}
