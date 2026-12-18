/**
 * Test helpers: the same in-process world the worked examples use (a
 * server and devices on one virtual clock with seeded randomness), plus a
 * few small shortcuts.
 *
 * Author: Animesh Kumar Dubey
 */

import { seededBytes } from '../src/clock.js';
import { unb64 } from '../src/crypto.js';

export { plaintextOnServer, world } from '../scripts/scenarios.js';

export const S = 1000;

/** A deterministic `rand(n)` for crypto in unit tests. */
export const rand = (seed = 't') => seededBytes(seed);

/** Message entries waiting for a device (receipts skipped). */
export const messagesFor = (w, d) => w.server.fetch(d.deviceId).filter((e) => e.type === 'message');

/** The parsed pairwise body of an entry. */
export const bodyOf = (entry) => JSON.parse(unb64(entry.own).toString('utf8'));

/** Texts a poll delivered. */
export const texts = async (device, o) => (await device.poll(o)).map((m) => m.text);

/** Expects a promise to reject with an error whose message matches `re`. */
export async function rejects(promise, re) {
  try {
    await promise;
  } catch (err) {
    if (re && !re.test(err.message)) throw new Error(`rejected with "${err.message}", expected ${re}`);
    return err;
  }
  throw new Error(`expected a rejection matching ${re}`);
}
