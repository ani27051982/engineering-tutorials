/**
 * Test helpers.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { startService } from '../src/index.js';
import { TEST_KEYS } from '../scripts/world.js';

export { CLEAN, Judge } from '../scripts/judge.js';
export { FLEET, TEST_KEYS, world } from '../scripts/world.js';

/** Checks that something is refused with a code. */
export async function refused(code, work) {
  const err = await Promise.resolve().then(work).then(() => assert.fail(`expected ${code}, and it worked`), (e) => e);
  assert.equal(err.code, code, err.stack);
  return err;
}

/** Waits for a state, however long the machine needs for it. Half a minute means that it never comes. */
export async function until(what, condition) {
  const end = Date.now() + 30_000;
  while (!(await condition())) {
    if (Date.now() > end) assert.fail(`still waiting: ${what}`);
    await new Promise((resolve) => setTimeout(resolve, 2));
  }
}

/**
 * Time that only moves when the test says so, for real sockets. Limits, logins, meters and leases see the time of the
 * test. Work takes a moment, whatever its size, and only a call that hangs for half a minute meets a real timeout.
 */
export function steppedTime(start = 1_800_000_000_000) {
  let now = start;
  return {
    now: () => now,
    advance: (ms) => (now += ms),
    after(_ms, fn) {
      const t = setTimeout(fn, 30_000);
      return () => clearTimeout(t);
    },
    sleep: () => new Promise((resolve) => setTimeout(resolve, 1)),
  };
}

/** The service on real ports, with a client that signs in, for customers and for operators. */
export async function service(options = {}) {
  const lines = [];
  const s = await startService({ keys: TEST_KEYS, write: (l) => lines.push(JSON.parse(l)), ...options });
  const http = async (url, token, method, path, { body, key, headers = {} } = {}) => {
    const res = await fetch(url + path, {
      method, headers: { ...(token && { authorization: `Bearer ${token}` }), ...(key && { 'idempotency-key': key }), ...headers }, body: body === undefined || typeof body === 'string' ? body : JSON.stringify(body),
    });
    const text = await res.text();
    return { status: res.status, headers: res.headers, text, body: res.headers.get('content-type').startsWith('application/json') ? JSON.parse(text) : null };
  };
  const ask = (tenant, method, path, o) => http(s.url, s.platform.login(tenant), method, path, o);
  const operate = (role, method, path, o) => http(s.adminUrl, s.platform.adminLogin(role === 'viewer' ? 'vera' : 'oscar', role), method, path, o);
  return { ...s, lines, http, ask, operate };
}

/** A map with shared servers of size L in zones a, b, c, and customers `{name: [server, share, gb?, copy?]}`. */
export function mapWith(customers, servers = { s1: ['a'], s2: ['b'], s3: ['c'] }) {
  const map = { version: 1, servers: {}, tenants: {}, units: {} };
  for (const [id, [zone, kind = 'shared', size = 'L']] of Object.entries(servers)) map.servers[id] = { zone, kind, size };
  for (const [name, [server, share, gb = 1, copy = null]] of Object.entries(customers)) {
    map.tenants[name] = { plan: 'starter', units: [name], branches: null };
    map.units[name] = { tenant: name, server, epoch: 1, copy, need: shareOf(share), gb, movedAt: 0 };
  }
  return map;
}

/** The need of a customer who takes this share of a server of size L, in CPU and in connections. */
export const shareOf = (share) => ({ cpu: 8 * share, memory: 1, disk: 1, connections: 800 * share });
