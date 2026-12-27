/**
 * Everything in one process: the map store, the servers with their databases, gateways with routers, the meter, the
 * planner and the mover. The parts talk through `net`, over HTTP or in memory, and take the time from `timers`.
 *
 * Nothing here runs by itself until `run` is called. Tests and examples take the steps one by one: `measure`, `plan`,
 * `carryOut`, `sweep`.
 * @module platform
 *
 * @author Animesh Kumar Dubey
 */

import { Database } from './database.js';
import { Refused } from './errors.js';
import { Gateway } from './gateway.js';
import { secrets, signLogin } from './keys.js';
import { MapStore } from './map-store.js';
import { Metrics } from './metrics.js';
import { Mover } from './mover.js';
import { MemoryNet } from './net.js';
import { Ledger, routerCopy } from './placement-map.js';
import { Planner } from './planner.js';
import { SIZES, fullest } from './resources.js';
import { Router } from './router.js';
import { AppServer } from './server.js';
import { needOf } from './sizer.js';
import { UsageMeter } from './usage.js';

/** A small customer, for a sign-up that says nothing about its size. */
export const SMALL = Object.freeze({ cpu: 0.1, memory: 0.2, disk: 1, connections: 4 });

/** The running system. */
export class Platform {
  #waiting = new Set(); // loops that wait for their next turn: a function for each that calls it off

  /**
   * @param {object} o
   * @param {object} o.timers
   * @param {(p: Platform) => object} [o.net] makes the network; in memory unless told otherwise
   * @param {object} [o.keys] from `secrets`
   * @param {(msg: string, fields: object) => void} [o.log]
   * @param {object} [o.database] options of Database
   * @param {object} [o.server] options of AppServer: `queue`, `workMs`
   * @param {object} [o.limits] of the Planner
   * @param {object} [o.meter] options of UsageMeter
   * @param {object} [o.mover] options of Mover
   * @param {object} [o.gateway] options of Gateway: `plans`, `timeoutMs`
   * @param {(id: string) => Promise<void>} [o.onServer] called for each new server, for example to give it a port
   * @param {(id: string) => Promise<void>} [o.onGone] called when a server was closed for good
   */
  constructor({ timers, net, keys = secrets(), log = () => {}, database = {}, server = {}, limits = {}, meter = {}, mover = {}, gateway = {}, store = {}, onServer = async () => {}, onGone = async () => {} }) {
    Object.assign(this, { timers, keys, log, options: { database, server, gateway }, onServer, onGone });
    this.servers = new Map();
    this.nextServer = 1;
    this.store = new MapStore({ timers, ...store });
    this.net = net ? net(this) : new MemoryNet({ servers: this.servers, timers, controlKey: keys.control });
    this.meter = new UsageMeter(meter);
    this.planner = new Planner(limits);
    this.mover = new Mover({ store: this.store, net: this.net, ...mover });
    this.metrics = new Metrics();
    this.gateways = [];
    this.problems = [];
    this.plannerOn = true;
    this.stopped = false;
    this.#publish();
  }

  /** Starts a server and enters it into the map. @param {{zone: string, kind: 'shared'|'own'|'spare', size: string}} spec @returns {Promise<string>} its id */
  async startServer({ zone, kind, size }) {
    const id = `s${this.nextServer++}`;
    const db = new Database(id, this.options.database);
    const { queue, ...rest } = this.options.server;
    // Who lives alone may use all of the server. The cap is for places with neighbours.
    const alone = kind === 'own' ? { maxRunning: SIZES[size].cpu } : {};
    this.servers.set(id, new AppServer({ id, db, keys: this.keys, timers: this.timers, meter: this.meter, workers: SIZES[size].cpu, queue: { ...alone, ...queue }, ...rest }));
    await this.onServer(id);
    this.store.addServer(id, { zone, kind, size });
    this.log('server started', { server: id, zone, kind, size });
    return id;
  }

  /** A gateway with a router of its own, which knows the map from the start. @returns {Promise<Gateway>} */
  async addGateway() {
    const router = new Router({ fetchMap: async () => routerCopy(this.store.read()), net: this.net, key: this.keys.hop, timers: this.timers });
    await router.refresh();
    const gateway = new Gateway({ router, loginKey: this.keys.login, timers: this.timers, meter: this.meter, metrics: this.metrics, log: this.log, ...this.options.gateway });
    this.gateways.push(gateway);
    return gateway;
  }

  /**
   * A new customer on a shared server. The entry in the map and the place for the rows are made in one go, with no
   * `await` in between: a router never learns about a place that is not ready.
   * @param {string} name @param {{plan?: string, server: string, copy?: string|null, need?: object, gb?: number}} o
   */
  signUp(name, { plan = 'starter', server, copy = null, need = SMALL, gb = 1 }) {
    if (!this.servers.has(server)) throw new Refused(409, 'no_server', `there is no server ${server}`);
    this.store.addTenant(name, { plan, server, copy, need, gb });
    this.servers.get(server).db.create(name, name, 1);
  }

  /** A customer has left: first the map, so that nobody asks for them any more, then the rows. @param {string} name */
  signOut(name) {
    const { tenants, units } = this.store.read();
    const homes = (Object.hasOwn(tenants, name) ? tenants[name].units : []).map((unit) => [unit, this.servers.get(units[unit].server)]);
    if (homes.some(([, server]) => !server.up)) throw new Refused(503, 'server_down', 'the rows cannot be deleted while the server is down');
    this.store.removeTenant(name);
    for (const [unit, server] of homes) {
      server.db.drop(unit);
      this.meter.forget(unit);
    }
  }

  /** A login for a customer. @param {string} tenant @param {number} [ms] how long it is good for */
  login(tenant, ms = 3_600_000) {
    return signLogin(this.keys.login, { sub: tenant, aud: 'customer', exp: this.timers.now() + ms });
  }

  /** A login for an operator. @param {string} name @param {'viewer'|'operator'} role */
  adminLogin(name, role, ms = 3_600_000) {
    return signLogin(this.keys.admin, { sub: name, aud: 'admin', role, exp: this.timers.now() + ms });
  }

  /** Asks every server for the levels of its customers, and books what everybody needs now: CPU and disk as measured. */
  measure() {
    const now = this.timers.now();
    const { units } = this.store.read();
    const sizes = {};
    for (const [unit, u] of Object.entries(units)) {
      const server = this.servers.get(u.server);
      if (server.up && server.db.stateOf(unit) === 'open') this.meter.level(unit, server.levels(unit), now);
      const seen = needOf({ hours: this.meter.hours(unit, now), recentCpu: this.meter.recentCpu(unit, now), booked: u.need });
      // The servers here cannot tell how much memory and how many connections a customer holds. What nobody has measured
      // stays as it was booked: a zero in its place would make somebody who holds 700 connections look small.
      const need = { ...seen, memory: u.need.memory, connections: u.need.connections };
      sizes[unit] = { need, gb: Math.max(u.gb, need.disk) };
    }
    this.store.book(sizes);
  }

  /** What the planner would do now. Changes nothing but its own count of rounds. */
  plan() {
    const map = this.store.read();
    const { proposals, problems } = this.planner.round(map, this.store.openMoves(), {
      now: this.timers.now(), shares: (unit) => this.meter.branchShares(unit, this.timers.now()),
    });
    this.problems = problems;
    for (const problem of problems) this.log('problem', { problem });
    return proposals.map((p) => ({ ...p, version: map.version }));
  }

  /**
   * Carries out one proposal: starts the servers it needs, writes the move into the journal, runs it.
   * @param {object} proposal with the `version` of the map that it was planned with; without one, the map of this moment
   * @returns {Promise<{id: number, outcome: string}>}
   */
  async carryOut(proposal) {
    let expected = proposal.version ?? this.store.read().version;
    const names = new Map(); // of the plan -> of the server that was started
    for (const s of proposal.start) {
      names.set(s.server, await this.startServer(s));
      expected++; // that was us
    }
    const real = (id) => names.get(id) ?? id;
    const targets = proposal.targets.map((t) => ({ ...t, server: real(t.server), copy: real(t.copy) }));
    // Refused if anybody else has changed the map since: there may be a second planner, with the same good idea.
    const { id } = this.store.openMove({ ...proposal, targets }, expected);
    this.log('move', { move: id, unit: proposal.unit, to: targets.map((t) => t.server), reason: proposal.reason });
    const outcome = await this.mover.run(id);
    this.log('move finished', { move: id, outcome });
    if (outcome === 'done') for (const t of targets) if (t.unit !== proposal.unit) this.meter.forget(proposal.unit);
    return { id, outcome };
  }

  /**
   * One complete round of the planner: measure, plan, carry out the first proposal. The others were planned for a map
   * that has just changed, so they wait for the next round.
   * @returns {Promise<{id?: number, outcome: string}|null>} what became of it, or null if there was nothing to do
   */
  async round() {
    if (!this.plannerOn) return null;
    this.measure();
    const [first] = this.plan();
    const done = first ? await this.carryOut(first).catch((err) => ({ outcome: err.message })) : null;
    await this.closeEmpty();
    return done;
  }

  /**
   * Turns off own servers that nobody lives on any more: a customer has moved to a larger one, or a move was refused
   * after its server had been started. Routers with an old map do not reach it, ask for the new map, and go on.
   * @returns {Promise<string[]>}
   */
  async closeEmpty() {
    const { servers, units } = this.store.read();
    const used = new Set([...Object.values(units), ...this.store.openMoves().flatMap((m) => [{ server: m.source }, ...m.targets])].map((u) => u.server));
    const empty = Object.keys(servers).filter((id) => servers[id].kind === 'own' && !used.has(id));
    for (const id of empty) await this.#closeServer(id);
    return empty;
  }

  async #closeServer(id) {
    this.store.removeServer(id);
    this.servers.get(id).crash();
    this.servers.delete(id);
    await this.onGone(id);
    this.log('server closed', { server: id });
  }

  /**
   * After customers have left: empties one shared server into the others and closes it, if few enough GB have to move.
   * @param {number} maxGb @returns {Promise<string|null>} the server that was closed
   */
  async tidy(maxGb) {
    const map = this.store.read();
    const plan = this.planner.closing(map, this.store.openMoves(), { now: this.timers.now(), maxGb });
    if (plan === null) return null;
    this.store.setCopies(plan.copies, map.version);
    for (const p of plan.proposals) if ((await this.carryOut(p)).outcome !== 'done') return null; // the next round looks again
    await this.#closeServer(plan.server);
    return plan.server;
  }

  /** Finishes what dead movers and dead servers have left. */
  sweep() {
    return this.mover.sweep([...this.servers.values()].filter((s) => s.up).map((s) => s.id));
  }

  /**
   * Repeats rounds, sweeps and map refreshes until `stop`. The meter looks at the last three complete minutes, so the
   * rounds are three minutes apart: two rounds in a row see six different minutes, and not one bad one twice. A sweep
   * comes much more often, because a customer may be waiting behind the fence of a dead mover.
   * @param {{refreshMs?: number, roundMs?: number, sweepMs?: number}} [o]
   */
  run({ refreshMs = 1000, roundMs = 180_000, sweepMs = 5000 } = {}) {
    const every = (ms, work) => {
      const cancel = this.timers.after(ms, async () => {
        this.#waiting.delete(cancel);
        await work().catch((err) => this.log('error', { error: err.message }));
        if (!this.stopped) every(ms, work);
      });
      this.#waiting.add(cancel);
    };
    every(refreshMs, () => Promise.all(this.gateways.map((g) => g.router.refresh())));
    every(roundMs, () => this.round());
    every(sweepMs, () => this.sweep());
  }

  /** Ends the loops, those that wait for their next turn at once. */
  stop() {
    this.stopped = true;
    for (const cancel of this.#waiting) cancel();
    this.#waiting.clear();
  }

  #publish() {
    const { metrics, store } = this;
    const gauge = (name, help, read) => metrics.onDemand(name, 'gauge', help, read);
    const counter = (name, help, read) => metrics.onDemand(name, 'counter', help, read);
    const perServer = (read) => () => [...this.servers.values()].map((s) => [{ server: s.id }, read(s)]);
    const ledger = () => new Ledger(store.map, store.unfinished());
    gauge('placement_map_version', 'Version of the map in the store.', () => [[{}, store.map.version]]);
    gauge('router_map_version', 'Version of the map in each router.', () => this.gateways.map((g, i) => [{ router: i + 1 }, g.router.map?.version ?? 0]));
    gauge('server_up', '1 if the server is running.', perServer((s) => (s.up ? 1 : 0)));
    gauge('server_booked_share', 'Booked share of the fullest resource, without the reserve.', () => {
      const l = ledger();
      return Object.keys(l.servers).map((id) => {
        const { resource, share } = fullest(l.load.get(id), l.capacity(id));
        return [{ server: id, kind: l.servers[id].kind, resource }, Math.round(share * 1000) / 1000];
      });
    });
    gauge('server_waiting', 'Requests in the queue.', perServer((s) => s.queue.waiting));
    counter('server_refused_total', 'Requests refused by the queue.', () => [...this.servers.values()].flatMap((s) => Object.entries(s.refusals).map(([reason, n]) => [{ server: s.id, reason }, n])));
    gauge('tenant_booked_cores', 'Cores booked per customer and unit.', () => Object.entries(store.map.units).map(([unit, u]) => [{ tenant: u.tenant, unit, server: u.server }, Math.round(u.need.cpu * 1000) / 1000]));
    gauge('moves', 'Moves by state.', () => {
      const n = { copying: 0, switching: 0, switched: 0, calling_off: 0, done: 0, called_off: 0 };
      for (const m of store.moves.values()) n[m.state]++;
      return Object.entries(n).map(([state, v]) => [{ state }, v]);
    });
    gauge('planner_problems', 'Customers the planner cannot help without a person.', () => [[{}, this.problems.length]]);
    counter('router_events_total', 'What the routers had to do because of moves and failures.', () => {
      const sum = {};
      for (const g of this.gateways) for (const [k, v] of Object.entries(g.router.stats)) sum[k] = (sum[k] ?? 0) + v;
      return Object.entries(sum).map(([event, n]) => [{ event }, n]);
    });
  }
}
