/**
 * Test helpers: a pipeline on a virtual clock that records every terminal
 * outcome, and quick ways to publish whole orders.
 *
 * Author: Animesh Kumar Dubey
 */

import { mulberry32, SimClock } from '../src/clock.js';
import { orderEvents } from '../src/messages.js';
import { createPipeline } from '../src/pipeline.js';

export const S = 1000;

/**
 * A started pipeline on a SimClock (4 partitions unless given).
 * @param {object} [o] createPipeline options
 */
export function world(o = {}) {
  const clock = new SimClock();
  const log = [];
  const p = createPipeline({
    clock, rand: mulberry32(7), partitions: 4, ...o,
    onTerminal: (rec, outcome, kind, where, err) => log.push({ key: rec.key, seq: rec.value?.seq, outcome, kind, where, err, at: clock.now(), messageId: rec.headers['message-id'] }),
  }).start();
  return { clock, p, log, run: (ms) => clock.run(clock.now() + ms), until: (t) => clock.run(t) };
}

/**
 * Publishes the three events of an order, `gapMs` apart.
 * @param {ReturnType<typeof world>} w
 * @param {string} id
 * @param {{warehouse?: string, items?: object[], poison?: boolean, gapMs?: number, at?: number}} [o]
 */
export function placeOrder(w, id, { warehouse = 'w-0', items, poison = false, gapMs = 100, at = w.clock.now() } = {}) {
  const ev = orderEvents(id, { warehouse, ...(items ? { items } : {}) });
  if (poison) ev[0].items = [{ sku: 'sku-1', qty: 2 }];
  ev.forEach((e, k) => w.clock.after(Math.max(0, at - w.clock.now()) + k * gapMs, () => w.p.publish(e)));
  return ev;
}

/** The terminal outcomes of one key, in the order they happened. */
export const outcomesOf = (w, key) => w.log.filter((x) => x.key === key).map((x) => `${x.seq}:${x.outcome}`);
