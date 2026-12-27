/**
 * Starts the service over real HTTP and, when run directly, fills it with a few customers:
 *
 *   PORT=18158 node src/index.js        customers on 18158, admin on a free port
 *   . .run/env                          the addresses and some logins, for curl
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { mkdirSync, writeFileSync } from 'node:fs';
import { Admin } from './admin.js';
import { realTimers } from './clock.js';
import { adminDoor, customerDoor, listen, serverDoor } from './http.js';
import { secrets } from './keys.js';
import { jsonLogger } from './log.js';
import { HttpNet } from './net.js';
import { Platform } from './platform.js';

/** Servers at the start: three shared ones in three zones, and a spare one that waits for the death of an own server. */
const FLEET = Object.freeze([
  { zone: 'a', kind: 'shared', size: 'L' },
  { zone: 'b', kind: 'shared', size: 'L' },
  { zone: 'c', kind: 'shared', size: 'L' },
  { zone: 'c', kind: 'spare', size: 'XL' },
]);

/**
 * The whole system on loopback ports.
 * @param {object} [o] options of Platform, and:
 * @param {number} [o.port] of the customers' door; 0 picks a free one
 * @param {(line: string) => void} [o.write] where log lines go; nowhere by default
 * @param {object[]} [o.fleet] the servers at the start
 * @returns {Promise<object>} the platform, the addresses, and `kill`, `restart`, `close`
 */
export async function startService({ port = 0, write = () => {}, fleet = FLEET, timers = realTimers, keys = secrets(process.env), ...options } = {}) {
  const ports = new Map();
  const doors = new Map();
  const openDoor = async (id) => {
    const door = await listen(serverDoor(platform.servers.get(id)));
    doors.set(id, door);
    ports.set(id, door.port);
  };
  const platform = new Platform({
    timers, keys, log: jsonLogger(write, timers.now), net: () => new HttpNet({ ports, timers, controlKey: keys.control }), onServer: openDoor, onGone: (id) => closeDoor(id), ...options,
  });
  for (const s of fleet) await platform.startServer(s);
  const gateway = await platform.addGateway();
  // The address goes with the server. The system may give the same port to the next one that starts, and a call for a
  // dead server must not end up there.
  const closeDoor = async (id) => {
    ports.delete(id);
    await doors.get(id)?.close(); // a server that was killed before has no door any more
    doors.delete(id);
  };
  const kill = async (id) => {
    platform.servers.get(id).crash();
    await closeDoor(id);
  };
  const restart = async (id) => {
    if (platform.servers.get(id).up) return; // or it would get a second door, and nobody would ever close the first
    platform.servers.get(id).restart();
    await openDoor(id);
  };
  const admin = new Admin(platform, { lab: { kill, restart } });
  const front = await listen(customerDoor(gateway, {
    health: () => ({ status: 'ok', mapVersion: gateway.router.map.version, planner: platform.plannerOn ? 'on' : 'off' }),
  }), port);
  const back = await listen(adminDoor(admin));
  const close = async () => {
    platform.stop();
    await Promise.all([front, back, ...doors.values()].map((d) => d.close()));
  };
  return { platform, gateway, admin, url: `http://127.0.0.1:${front.port}`, adminUrl: `http://127.0.0.1:${back.port}`, kill, restart, close };
}

/** Four customers for `make run`. */
export function seed(platform) {
  const [a, b, c] = [...platform.servers.keys()];
  platform.signUp('acme', { plan: 'enterprise', server: a, copy: b, need: { cpu: 2, memory: 4, disk: 40, connections: 40 }, gb: 40 });
  platform.signUp('bolt', { server: a, copy: b });
  platform.signUp('corner', { server: b, copy: c });
  platform.signUp('dune', { plan: 'business', server: c, copy: a });
}

/**
 * What `make run` writes for curl. Good for an hour, and worth nothing once the process has ended, unless the keys were
 * given. The number says which process that is.
 */
export function envFile({ url, adminUrl, platform }) {
  const lines = { SERVER_PID: process.pid, SHOP: url, ADMIN: adminUrl, ACME: platform.login('acme'), BOLT: platform.login('bolt'), VIEWER: platform.adminLogin('vera', 'viewer'), OPERATOR: platform.adminLogin('oscar', 'operator') };
  return Object.entries(lines).map(([k, v]) => `${k}=${v}\n`).join('');
}

/** The program: `make run`. @param {{port: number, dir: URL, write: (line: string) => void}} o */
export async function main({ port, dir, write }) {
  const service = await startService({ port, write });
  seed(service.platform);
  await service.gateway.router.refresh();
  service.platform.run();
  mkdirSync(dir, { recursive: true });
  writeFileSync(new URL('env', dir), envFile(service), { mode: 0o600 });
  for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => service.close().then(() => process.exit(0)));
  return service;
}

if (process.argv[1] === import.meta.filename) {
  await main({ port: Number(process.env.PORT ?? 18158), dir: new URL('../.run/', import.meta.url), write: (line) => process.stdout.write(`${line}\n`) });
}
