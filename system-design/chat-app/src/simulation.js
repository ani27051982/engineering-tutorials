/**
 * Deterministic load simulation on a virtual clock (used by `make load-test`
 * and pinned by tests/regression/golden/load_test.json).
 *
 * It drives the REAL scaled code: PartitionedMessageStore (seq allocation,
 * dedupe, replication), DeliveryService (fan-out on write or read, resume),
 * SessionRegistry and Router (one RPC per gateway), DeviceClient (dedupe and
 * per-conversation ordering), OutgoingQueue (retries with the same client
 * id), backoffDelay (reconnect with or without jitter), HeartbeatCoalescer,
 * PresenceTracker and LazyPresence. What it models is only what one process
 * cannot have: network delays and the CPU time of gateways and partitions.
 * Every gateway and every partition leader is a FIFO server; a gateway
 * refuses a new handshake (admission control) when its queue is already
 * longer than 500 ms, and the client retries after its backoff.
 *
 * Scenario: thousands of users with one or two devices in direct chats,
 * small groups and two 1,000-member groups send messages for 15 s. In the
 * crash configurations one of the four gateways dies at 6 s: its devices
 * notice, reconnect to the others (the load balancer stops sending new
 * connections to it after a 1 s health check), resume from their cursors
 * and resend whatever was not acknowledged; it restarts empty at 16 s.
 *
 * At the end every member device must hold every message of every
 * conversation exactly once and in order. Lost messages, duplicates
 * delivered to the app and out-of-order deliveries are counted by an
 * observer that does not trust DeviceClient, and must all be 0.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { backoffDelay } from './backoff.js';
import { ManualClock } from './clock.js';
import { DeviceClient, OutgoingQueue } from './device.js';
import { DeliveryService, UserInboxes } from './fanout.js';
import { Router, SessionRegistry } from './gateway.js';
import { percentile } from './metrics.js';
import { PartitionedMessageStore, fnv1a32 } from './partitioning.js';
import { HeartbeatCoalescer, LazyPresence, applyBatch } from './presence-scale.js';
import { PresenceTracker } from './presence.js';

/**
 * mulberry32: a tiny seeded PRNG, so the "random" workload is identical on every run.
 * @param {number} seed
 * @returns {() => number} uniform floats in [0, 1)
 */
export function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** A min-heap of timed callbacks; ties run in scheduling order. */
export class EventQueue {
  constructor() {
    this.heap = [];
    this.n = 0;
  }

  /** @param {number} t @param {() => void} fn */
  at(t, fn) {
    const h = this.heap;
    const e = { t, n: this.n++, fn };
    h.push(e);
    let i = h.length - 1;
    while (i > 0) {
      const p = (i - 1) >> 1;
      if (EventQueue.less(h[p], e)) break;
      h[i] = h[p];
      i = p;
    }
    h[i] = e;
  }

  static less(a, b) {
    return a.t < b.t || (a.t === b.t && a.n < b.n);
  }

  /** @returns {{t: number, fn: () => void}|undefined} */
  pop() {
    const h = this.heap;
    if (h.length === 0) return undefined;
    const top = h[0];
    const last = h.pop();
    if (h.length > 0) {
      let i = 0;
      for (;;) {
        const l = 2 * i + 1;
        if (l >= h.length) break;
        const r = l + 1;
        const c = r < h.length && EventQueue.less(h[r], h[l]) ? r : l;
        if (EventQueue.less(last, h[c])) break;
        h[i] = h[c];
        i = c;
      }
      h[i] = last;
    }
    return top;
  }

  get size() {
    return this.heap.length;
  }
}

/** The modelled deployment and traffic. */
export const WORKLOAD = Object.freeze({
  users: 3000,
  secondDeviceFraction: 0.3,
  directConversations: 3000,
  smallGroups: 600,
  smallGroupMin: 3,
  smallGroupMax: 12,
  largeGroups: 2,
  largeGroupSize: 1000,
  messagesPerSec: 1000,
  share: { direct: 0.6, small: 0.38, large: 0.02 },
  durationSec: 15,
  drainSec: 45,
  gateways: 4,
  partitions: 8,
  crashGateway: 'g1',
  crashAtSec: 6,
  healthCheckSec: 1,
  restartAfterSec: 10,
  netMs: 30, // client <-> gateway, one way, plus an exponential part
  netJitterMs: 10,
  internalMs: 1, // gateway <-> partition, one way
  gwSendMs: 0.1,
  gwDeliverMs: 0.05, // per device pushed
  gwHandshakeMs: 3, // TLS + auth + registry write
  gwAdmissionMs: 500,
  partAppendMs: 0.3,
  partInboxWriteMs: 0.02, // per member, fan-out on write only
  partResumeBaseMs: 0.5,
  partResumePerReadMs: 0.2,
  partResumePerMessageMs: 0.005,
  heartbeatEverySec: 10,
  coalesceEverySec: 1,
  presenceTimeoutSec: 30,
  visibleContacts: 20,
  reconnect: { baseMs: 2000, capMs: 30_000 },
  peakWindowMs: 100,
  seed: 2026,
});

/** The configurations compared. */
export const CONFIGS = Object.freeze([
  { name: 'no crash', crash: false, jitter: 'full', threshold: 100 },
  { name: 'crash, reconnect without jitter', crash: true, jitter: 'none', threshold: 100 },
  { name: 'crash, reconnect with full jitter', crash: true, jitter: 'full', threshold: 100 },
  { name: 'crash, jitter, fan-out on write for all', crash: true, jitter: 'full', threshold: Infinity },
]);

const r1 = (x) => Math.round(x * 10) / 10;

/**
 * Builds the population: users, devices and conversations (same for every config).
 * @param {object} w workload
 * @returns {{users: string[], devicesOf: Map<string, string[]>, conversations: {id: string, kind: string, members: string[]}[], byKind: Record<string, string[]>, visible: Map<string, string[]>}}
 */
export function population(w) {
  const rand = mulberry32(w.seed);
  const users = Array.from({ length: w.users }, (_, i) => `u${i}`);
  const devicesOf = new Map(users.map((u) => [u, rand() < w.secondDeviceFraction ? [`${u}.phone`, `${u}.laptop`] : [`${u}.phone`]]));
  const conversations = [];
  const byKind = { direct: [], small: [], large: [] };
  const pick = () => users[Math.floor(rand() * users.length)];
  const seenPairs = new Set();
  while (byKind.direct.length < w.directConversations) {
    const a = pick();
    const b = pick();
    if (a === b) continue;
    const [x, y] = [a, b].sort();
    const id = `dm:${x}:${y}`;
    if (seenPairs.has(id)) continue;
    seenPairs.add(id);
    conversations.push({ id, kind: 'direct', members: [x, y] });
    byKind.direct.push(id);
  }
  const group = (kind, prefix, i, size) => {
    const members = new Set();
    while (members.size < size) members.add(pick());
    const id = `${prefix}${i}`;
    conversations.push({ id, kind, members: [...members].sort() });
    byKind[kind].push(id);
  };
  for (let i = 0; i < w.smallGroups; i++) group('small', 'sg', i, w.smallGroupMin + Math.floor(rand() * (w.smallGroupMax - w.smallGroupMin + 1)));
  for (let i = 0; i < w.largeGroups; i++) group('large', 'lg', i, w.largeGroupSize);
  // The contacts a device shows on screen: people from direct chats and small groups.
  const contacts = new Map(users.map((u) => [u, new Set()]));
  for (const c of conversations) {
    if (c.kind === 'large') continue;
    for (const m of c.members) for (const o of c.members) if (o !== m) contacts.get(m).add(o);
  }
  const visible = new Map(users.map((u) => [u, [...contacts.get(u)].sort().slice(0, w.visibleContacts)]));
  return { users, devicesOf, conversations, byKind, visible };
}

/**
 * Runs one configuration.
 * @param {{name: string, crash: boolean, jitter: 'none'|'full', threshold: number}} config
 * @param {object} [workload]
 * @returns {object} the row for the results table
 */
export function simulate(config, workload = WORKLOAD) {
  const w = workload;
  const pop = population(w);
  const tapRand = mulberry32(w.seed + 1); // the same taps in every config
  const netRand = mulberry32(w.seed + 2);
  const backoffRand = mulberry32(w.seed + 3);
  const phaseRand = mulberry32(w.seed + 4);
  const clock = new ManualClock(Date.UTC(2026, 11, 17));
  const t0 = clock.now();
  const q = new EventQueue();
  const at = (t, fn) => q.at(t, fn);
  const now = () => clock.now();
  const net = () => w.netMs - Math.log(1 - netRand()) * w.netJitterMs;

  // The real components.
  const store = new PartitionedMessageStore({ partitions: w.partitions, clock });
  const registry = new SessionRegistry();
  const router = new Router({ registry });
  const delivery = new DeliveryService({ store, inboxes: new UserInboxes(), router, threshold: config.threshold });
  const tracker = new PresenceTracker({ clock, timeoutMs: w.presenceTimeoutSec * 1000 });
  const lazy = new LazyPresence();
  for (const c of pop.conversations) delivery.createConversation(c.id, c.members);
  const members = new Map(pop.conversations.map((c) => [c.id, c.members]));

  // Counters.
  const m = {
    taps: 0, stored: 0, duplicateAppends: 0, sendRetries: 0, inboxWrites: 0, deliveries: 0, routedToDeadGateway: 0,
    handshakes: 0, rejected: 0, refused: 0, resumeReads: 0, resumePagesCut: 0, presenceReads: 0, offlineFlaps: 0,
    presenceNotifications: 0, beats: 0, batches: 0, duplicatesToApp: 0, outOfOrder: 0,
  };
  const latencies = [];
  const reconnectTimes = [];
  const windows = { handshakes: new Map(), presence: new Map() };
  const bump = (map, n = 1) => {
    const k = Math.floor((now() - t0) / w.peakWindowMs);
    map.set(k, (map.get(k) ?? 0) + n);
  };

  // Gateways and partitions as FIFO servers.
  const gwIds = Array.from({ length: w.gateways }, (_, i) => `g${i}`);
  const gws = new Map(gwIds.map((id) => [id, { id, alive: true, healthy: true, inc: 0, freeAt: 0, coalescer: new HeartbeatCoalescer(id) }]));
  /** @returns {true|false|'reject'} */
  const gwWork = (gw, cost, fn, { admission = false } = {}) => {
    if (!gw.alive) return false;
    const start = Math.max(now(), gw.freeAt);
    if (admission && start - now() > w.gwAdmissionMs) return 'reject';
    gw.freeAt = start + cost;
    const inc = gw.inc;
    at(gw.freeAt, () => {
      if (gw.alive && gw.inc === inc) fn();
    });
    return true;
  };
  const parts = new Map();
  const partWork = (pid, cost, fn) => {
    let p = parts.get(pid);
    if (!p) parts.set(pid, (p = { freeAt: 0 }));
    const start = Math.max(now(), p.freeAt);
    p.freeAt = start + cost;
    at(p.freeAt, fn);
  };

  // Devices, connected at the start (no handshake cost: steady state).
  const devices = new Map();
  for (const user of pop.users) {
    for (const key of pop.devicesOf.get(user)) {
      const d = { key, user, conn: null, attempt: 0, downAt: 0, last: new Map() };
      d.client = new DeviceClient(user, key, {
        onDeliver: (msg) => {
          // An observer that checks the app's view independently of DeviceClient.
          const prev = d.last.get(msg.conversationId) ?? 0;
          if (msg.seq <= prev) m.duplicatesToApp++;
          else if (msg.seq !== prev + 1) m.outOfOrder++;
          d.last.set(msg.conversationId, Math.max(prev, msg.seq));
          if (!msg.clientMsgId.startsWith(`${key}-`)) {
            m.deliveries++;
            latencies.push(now() - Number(msg.body));
          }
        },
      });
      d.out = new OutgoingQueue(key, { session: 's1' });
      const gw = gwIds[fnv1a32(key) % gwIds.length];
      d.conn = { gw, session: registry.register(user, key, gw) };
      tracker.heartbeat(user, key);
      lazy.subscribe(key, pop.visible.get(user));
      devices.set(key, d);
    }
  }

  // -- sending ------------------------------------------------------------------
  const appendCost = (conv) => w.partAppendMs + (delivery.modeOf(conv) === 'write' ? members.get(conv).length * w.partInboxWriteMs : 0);

  const push = (message, plan) => {
    for (const [gwId, targets] of plan.byGateway) {
      at(now() + w.internalMs, () => {
        const gw = gws.get(gwId);
        const ok = gwWork(gw, w.gwDeliverMs * targets.length, () => {
          for (const t of targets) {
            const d = devices.get(t.device);
            if (!d.conn || d.conn.gw !== gwId) continue; // moved away meanwhile
            const session = d.conn.session;
            at(now() + net(), () => {
              if (d.conn?.session === session) d.client.receive(message);
            });
          }
        });
        if (!ok) m.routedToDeadGateway += targets.length;
      });
    }
  };

  const sendOne = (d, item) => {
    if (d.out.attempt(item.clientMsgId) > 1) m.sendRetries++;
    const conn = d.conn;
    const gw = gws.get(conn.gw);
    at(now() + net(), () => {
      gwWork(gw, w.gwSendMs, () => {
        at(now() + w.internalMs, () => {
          partWork(store.partitionOf(item.conversationId), appendCost(item.conversationId), () => {
            const r = delivery.send(d.user, d.key, item.conversationId, { body: item.body, clientMsgId: item.clientMsgId }, { push: false });
            if (r.duplicate) m.duplicateAppends++;
            else {
              m.stored++;
              m.inboxWrites += r.inboxWrites;
              push(r.message, r.plan);
            }
            // The acknowledgement goes back through the gateway the send came in on.
            at(now() + w.internalMs, () => {
              gwWork(gw, w.gwDeliverMs, () => {
                at(now() + net(), () => {
                  if (d.conn?.session !== conn.session) return; // lost with the connection; resent later
                  d.out.ack(item.clientMsgId);
                  d.client.receive(r.message);
                });
              });
            });
          });
        });
      });
    });
  };

  const tap = (d, conv) => {
    m.taps++;
    const item = d.out.enqueue(conv, String(now()), now());
    if (d.conn) sendOne(d, { ...item });
  };

  // -- connections ----------------------------------------------------------------
  const scheduleReconnect = (d) => {
    const delay = backoffDelay(d.attempt, { ...w.reconnect, jitter: config.jitter }, backoffRand);
    at(now() + delay, () => tryConnect(d));
  };
  const retry = (d) => {
    d.attempt++;
    scheduleReconnect(d);
  };

  const tryConnect = (d) => {
    m.handshakes++;
    bump(windows.handshakes);
    const healthy = gwIds.filter((id) => gws.get(id).healthy);
    const gw = gws.get(healthy[fnv1a32(`${d.key}#${d.attempt}`) % healthy.length]);
    // The hello carries the device's cursors, as they are when it is sent.
    const hello = { inboxCursor: d.client.inboxCursor, cursors: d.client.cursors() };
    at(now() + net(), () => {
      const ok = gwWork(gw, w.gwHandshakeMs, () => onHandshake(d, gw, hello), { admission: true });
      if (ok === true) return;
      if (ok === 'reject') m.rejected++;
      else m.refused++; // the load balancer had not noticed yet
      at(now() + net(), () => retry(d));
    });
  };

  const onHandshake = (d, gw, hello) => {
    const session = registry.register(d.user, d.key, gw.id); // register first ...
    d.conn = { gw: gw.id, session };
    gw.coalescer.beat(d.user, d.key);
    const inc = gw.inc;
    const pid = store.partitionOf(`inbox:${d.user}`);
    at(now() + w.internalMs, () => {
      const estimate = delivery.resume(d.user, hello, { limit: 1000 });
      const cost = w.partResumeBaseMs + w.partResumePerReadMs * estimate.reads + w.partResumePerMessageMs * estimate.messages.length;
      partWork(pid, cost, () => {
        const r = delivery.resume(d.user, hello, { limit: 1000 }); // ... replay second
        m.resumeReads += r.reads;
        if (r.hasMore) m.resumePagesCut++;
        at(now() + w.internalMs, () => {
          if (!gw.alive || gw.inc !== inc) return;
          gwWork(gw, w.gwDeliverMs * (r.messages.length + 1), () => {
            at(now() + net(), () => {
              if (d.conn?.session !== session) return;
              for (const msg of r.messages) d.client.receive(msg);
              d.client.inboxCursor = r.inboxCursor;
              reconnectTimes.push(now() - d.downAt);
              d.attempt = 0;
              const reads = lazy.subscribe(d.key, pop.visible.get(d.user)).length;
              m.presenceReads += reads;
              bump(windows.presence, reads);
              for (const item of d.out.unacked()) sendOne(d, item);
            });
          });
        });
      });
    });
  };

  const crash = (gwId) => {
    const gw = gws.get(gwId);
    gw.alive = false;
    gw.inc++;
    gw.coalescer = new HeartbeatCoalescer(gwId); // unsent beats die with the process
    for (const d of devices.values()) {
      if (d.conn?.gw !== gwId) continue;
      const session = d.conn.session;
      // The kernel resets the sockets; the device sees it one trip later.
      at(now() + net(), () => {
        if (d.conn?.session !== session) return;
        d.conn = null;
        d.downAt = now();
        d.attempt = 0;
        lazy.unsubscribe(d.key);
        scheduleReconnect(d);
      });
    }
    at(now() + w.healthCheckSec * 1000, () => {
      gw.healthy = false;
      registry.dropGateway(gwId);
    });
    at(now() + w.restartAfterSec * 1000, () => {
      gw.alive = true;
      gw.healthy = true;
      gw.inc++;
      gw.freeAt = now();
    });
  };

  // -- schedule -----------------------------------------------------------------
  const endMs = t0 + w.durationSec * 1000;
  const stopMs = endMs + w.drainSec * 1000;
  const kinds = ['direct', 'small', 'large'];
  const nextTap = (t) => {
    const next = t + (-Math.log(1 - tapRand()) * 1000) / w.messagesPerSec;
    if (next >= endMs) return;
    const u = tapRand();
    const kind = u < w.share.direct ? kinds[0] : u < w.share.direct + w.share.small ? kinds[1] : kinds[2];
    const list = pop.byKind[kind];
    const conv = list[Math.floor(tapRand() * list.length)];
    const ms = members.get(conv);
    const user = ms[Math.floor(tapRand() * ms.length)];
    const devs = pop.devicesOf.get(user);
    const key = devs[Math.floor(tapRand() * devs.length)];
    at(next, () => {
      tap(devices.get(key), conv);
      nextTap(next);
    });
  };
  nextTap(t0);

  for (const d of devices.values()) {
    const beat = (t) => {
      if (t >= stopMs) return;
      at(t, () => {
        if (d.conn && gws.get(d.conn.gw).alive) {
          gws.get(d.conn.gw).coalescer.beat(d.user, d.key);
          m.beats++;
        }
        beat(t + w.heartbeatEverySec * 1000);
      });
    };
    beat(t0 + phaseRand() * w.heartbeatEverySec * 1000);
  }
  for (let t = t0 + w.coalesceEverySec * 1000; t < stopMs; t += w.coalesceEverySec * 1000) {
    at(t, () => {
      for (const gw of gws.values()) {
        if (!gw.alive) continue;
        const batch = gw.coalescer.flush();
        if (batch) {
          m.batches++;
          applyBatch(tracker, batch);
        }
      }
      for (const user of tracker.sweep()) {
        m.offlineFlaps++;
        m.presenceNotifications += lazy.publish(user).length;
      }
      store.replicate();
    });
  }
  if (config.crash) at(t0 + w.crashAtSec * 1000, () => crash(w.crashGateway));

  // -- run ------------------------------------------------------------------------
  for (let e = q.pop(); e; e = q.pop()) {
    clock.set(e.t);
    e.fn();
  }

  // -- verify: every member device has every message, once, in order --------------
  let lost = 0;
  let expected = 0;
  let held = 0;
  for (const c of pop.conversations) {
    const last = store.lastSeq(c.id);
    for (const user of c.members) {
      for (const key of pop.devicesOf.get(user)) {
        const d = devices.get(key);
        expected += last;
        lost += last - (d.last.get(c.id) ?? 0);
      }
    }
  }
  let duplicatesDropped = 0;
  let unacked = 0;
  for (const d of devices.values()) {
    held += d.client.heldCount;
    duplicatesDropped += d.client.stats.duplicates;
    unacked += d.out.size;
  }
  const peak = (map) => (Math.max(0, ...map.values()) * 1000) / w.peakWindowMs;
  const lat = Float64Array.from(latencies);
  return {
    config: config.name,
    messagesPerSec: Math.round(m.stored / w.durationSec),
    deliveriesPerSec: Math.round(m.deliveries / w.durationSec),
    inboxWritesPerSec: Math.round(m.inboxWrites / w.durationSec),
    p50Ms: r1(percentile(lat, 50)),
    p95Ms: r1(percentile(lat, 95)),
    p99Ms: r1(percentile(lat, 99)),
    reconnects: reconnectTimes.length,
    reconnectPeakPerSec: peak(windows.handshakes),
    rejectedHandshakes: m.rejected,
    refusedByDeadGateway: m.refused,
    reconnectP50Ms: r1(percentile(reconnectTimes, 50)),
    reconnectP99Ms: r1(percentile(reconnectTimes, 99)),
    presenceReadsPeakPerSec: peak(windows.presence),
    offlineFlaps: m.offlineFlaps,
    routedToDeadGateway: m.routedToDeadGateway,
    sendRetries: m.sendRetries,
    duplicateAppendsDeduped: m.duplicateAppends,
    duplicatesDroppedByClients: duplicatesDropped,
    resumeReads: m.resumeReads,
    expectedDeliveries: expected,
    lostMessages: lost,
    duplicatesToApp: m.duplicatesToApp,
    outOfOrder: m.outOfOrder,
    heldAtEnd: held,
    unackedAtEnd: unacked,
    storedEqualsTaps: m.stored === m.taps,
    heartbeatsToGateways: m.beats,
    presenceBatches: m.batches,
  };
}

/**
 * Runs every configuration.
 * @param {object} [workload]
 * @returns {{workload: object, results: object[]}}
 */
export function runAll(workload = WORKLOAD) {
  return { workload: { ...workload }, results: CONFIGS.map((c) => simulate(c, workload)) };
}
