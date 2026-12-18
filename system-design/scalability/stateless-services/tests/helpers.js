/**
 * Test helpers: a small world on a virtual clock (clock, store, shared
 * pieces, a fleet behind a round-robin balancer) and a single instance.
 *
 * Author: Animesh Kumar Dubey
 */

import { createShared, idsFrom, ReminderSink, ShopInstance, STATELESS, writeConfig } from '../src/app.js';
import { mulberry32, SimClock } from '../src/clock.js';
import { KVStore, ObjectStore } from '../src/store.js';
import { Keyring } from '../src/tokens.js';

export { world } from '../scripts/scenarios.js';

export const T0 = 1_765_000_000_000;

/** One instance with its own store, for unit tests. */
export function single(options = STATELESS, { store = {}, shared = {}, config = {} } = {}) {
  const clock = new SimClock(T0);
  const kv = new KVStore({ clock, ...store });
  writeConfig(kv, config);
  const sh = createShared({ clock, store: kv, objects: new ObjectStore(), keyring: new Keyring({ seed: 'unit' }), newId: idsFrom(mulberry32(1)), sink: new ReminderSink(), ...shared });
  const inst = new ShopInstance('i-1', sh, options).start();
  let ip = 0;
  const call = (req, i = inst) => i.handle({ ip: `10.0.0.${++ip % 250}`, ...req });
  const login = (user = 'ann', i = inst) => call({ method: 'POST', path: '/login', body: { user } }, i).session;
  return { clock, store: kv, shared: sh, inst, call, login };
}
