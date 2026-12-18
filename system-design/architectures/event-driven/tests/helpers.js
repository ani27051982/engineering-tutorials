/**
 * Test helpers: a whole system on a virtual clock, a bare bus with one
 * consumer group, and a valid order.
 *
 * @author Animesh Kumar Dubey
 */

import { EventBus } from '../src/bus.js';
import { SimClock, mulberry32 } from '../src/clock.js';
import { ConsumerInstance } from '../src/consumer.js';
import { makeEvent } from '../src/events.js';
import { createLogger, LogStore } from '../src/log.js';
import { createSystem } from '../src/system.js';

/** A valid order body. */
export const order = (o = {}) => ({ customerId: 'c-1', restaurantId: 'r-1', city: 'Berlin', items: [{ sku: 'pizza', qty: 2, price: 9.5 }], ...o });

/**
 * A system on a virtual clock (costs 0 unless given), started.
 * @param {object} [o] createSystem options plus `logs` (log into a LogStore)
 */
export function simSystem({ logs = false, ...o } = {}) {
  const clock = new SimClock();
  const store = new LogStore({ max: 1_000_000 });
  const sys = createSystem({ clock, ...(logs ? { logger: createLogger({ sink: store.sink, clock }) } : {}), ...o }).start();
  return { clock, sys, store, run: (ms = 60_000) => clock.run(clock.now() + ms) };
}

/** Places `n` orders, one every `gapMs`, and returns their ids (filled as the clock runs). */
export function placeMany(clock, sys, n, gapMs = 1, input = (i) => order({ customerId: `c-${i}`, restaurantId: `r-${i % 7}` }), opts = () => ({})) {
  const ids = [];
  for (let i = 0; i < n; i++) clock.after(i * gapMs, () => ids.push(sys.place(input(i), opts(i)).order.orderId));
  return ids;
}

/**
 * A bus with one topic and one group of consumers that record what they
 * handle. `handle(event, record, member)` may throw.
 */
export function busWorld({ partitions = 4, members = 1, handle = () => {}, retentionRecords = Infinity, ...consumer } = {}) {
  const clock = new SimClock();
  const bus = new EventBus({ clock, retentionRecords });
  bus.createTopic('t', partitions);
  const group = bus.group('g');
  group.subscribe(['t']);
  const seen = [];
  const rand = mulberry32(7);
  const make = (id) => new ConsumerInstance({
    bus, group, id, clock, rand, handle: (e, r) => {
      handle(e, r, id);
      seen.push({ id: e.id, key: e.key, seq: e.data.seq, by: id, offset: r.offset, partition: r.partition });
    }, ...consumer,
  });
  const consumers = Array.from({ length: members }, (_, i) => make(`m-${i + 1}`).start());
  let n = 0;
  const publish = (key, data = {}) => {
    n++;
    return bus.publish('t', key, makeEvent({ id: `e-${n}`, type: 'Thing', key, correlationId: `c-${key}`, producer: 'test', orderVersion: 1, data: { seq: n, ...data } }));
  };
  return { clock, bus, group, consumers, seen, publish, make, run: (ms = 60_000) => clock.run(clock.now() + ms) };
}
