/**
 * A small installation on a virtual clock, for the worked examples and the tests: three shared servers in three
 * zones, a spare one, one gateway, and a client that signs in.
 * @module world
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualClock } from '../src/clock.js';
import { Platform } from '../src/platform.js';

/** Keys that are the same on every run. Only for examples and tests. */
export const TEST_KEYS = Object.freeze({ login: 'test-login-key', admin: 'test-admin-key', hop: 'test-hop-key', control: 'test-control-key' });

/** The servers s1 to s4. */
export const FLEET = Object.freeze([
  { zone: 'a', kind: 'shared', size: 'L' }, { zone: 'b', kind: 'shared', size: 'L' }, { zone: 'c', kind: 'shared', size: 'L' }, { zone: 'c', kind: 'spare', size: 'XL' },
]);

/** A client of one gateway. */
export function clientOf(platform, gateway) {
  return async (tenant, method, path, { body = '', key, headers = {}, token } = {}) => {
    const [p, query = ''] = path.split('?');
    const answer = await gateway.handle({
      method, path: p, query, body: typeof body === 'string' ? body : JSON.stringify(body),
      headers: { authorization: `Bearer ${token ?? platform.login(tenant)}`, 'x-request-id': 'r-1', ...(key === undefined ? {} : { 'idempotency-key': key }), ...headers },
    });
    return answer;
  };
}

/**
 * @param {object} [o] options of Platform, and `fleet`
 * @returns {Promise<{timers: VirtualClock, platform: Platform, gateway: object, ask: Function, go: Function}>} `go(fn)` runs an async function on the clock
 */
export async function world({ fleet = FLEET, timers = new VirtualClock(), ...options } = {}) {
  const platform = new Platform({ timers, keys: TEST_KEYS, ...options });
  const go = (fn) => timers.settle(fn);
  const gateway = await go(async () => {
    for (const s of fleet) await platform.startServer(s);
    return platform.addGateway();
  });
  return { timers, platform, gateway, ask: clientOf(platform, gateway), go };
}
