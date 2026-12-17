/**
 * Test helpers: a migrated world (legacy monolith, new stores, CDC) on a
 * virtual clock, and the in-process facade stack over it.
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualScheduler } from '../src/clock.js';
import { buildWorld, migrate } from '../src/index.js';
import { get, localStack, send } from '../src/local.js';

export { get, localStack, send };

/**
 * A world whose new stores already hold a full copy (backfill + CDC drained).
 * @param {object} [o] buildWorld options (map, orderBugs, seed)
 */
export async function migrated(o = {}) {
  const timers = new VirtualScheduler(0);
  const world = buildWorld({ timers, ...o });
  await migrate(world, timers);
  return { timers, world };
}

/** A migrated world plus a facade stack with the given routes. */
export async function stack(routes = {}, o = {}) {
  const { timers, world } = await migrated(o.world);
  return { timers, world, ...localStack(world, timers, { routes, ...o }) };
}

/** An order body for POST /orders. */
export const orderBody = (i = 1, currency = 'USD') => ({ customerId: `c-${String(1 + (i % 300)).padStart(5, '0')}`, currency, lines: [{ sku: `SKU-${1 + (i % 500)}`, qty: 1, priceCents: 1999 }] });

/** A seeded order id (o-0000001 .. o-0002000). */
export const orderId = (i) => `o-${String(i).padStart(7, '0')}`;
