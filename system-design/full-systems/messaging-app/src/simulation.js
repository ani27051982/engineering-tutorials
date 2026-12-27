/**
 * The New Year's Eve load test on a virtual clock.
 *
 * It drives the REAL server code (MessengerServer: directory, sequencing,
 * dedupe, sharded inboxes, connection registry, gateways with handshake
 * budgets, push wake-ups, receipts) and the real device-side delivery
 * buffer, with a modelled population and network around them:
 *
 *   users          1,500; 1 to 3 devices each (1.4 on average); 65% of
 *                  devices connected at the start, the rest asleep (75%
 *                  reachable by a content-free push) or switched off (they
 *                  come back at a random time in the first 8 minutes)
 *   conversations  1:1 between random users, and 150 groups (most 3 to 8
 *                  members, some 9 to 40, a few 41 to 128, one of 1,024
 *                  that gets 0.5% of the traffic)
 *   traffic        10 messages/s, then at midnight (t = 30 s) 80
 *                  messages/s for a minute, decaying over 90 seconds;
 *                  55% of them to groups; 240 s of sending, run to 600 s
 *   network        lognormal one-way delay (median 40 ms), a 2 Mbit/s
 *                  uplink for the sender, 0.5% of send responses lost (the
 *                  client resends the SAME envelope), 1% of acks lost (the
 *                  inbox delivers the entry again)
 *   servers        8 sequencer shards (FIFO, cost grows with fan-out),
 *                  8 inbox shards, 8 gateways (push cost per entry, 3
 *                  handshakes/s each in this scaled model; a refused
 *                  handshake still costs 0.3 of one)
 *   crash configs  gw-0 dies at t = 45 s, in the middle of the spike

 * The bodies are opaque bytes of realistic size: the crypto is exercised
 * by the scenarios, the tests and the real HTTP run; here what matters is
 * how many bytes and copies move, and when.
 *
 * Checked on every run: every message reaches every recipient device
 * exactly once and in order per conversation, after every device has come
 * online. Printed: end-to-end latency (sender pressing send to the
 * recipient device delivering), split by devices that were online when
 * the server accepted the message.
 * @module simulation
 *
 * Author: Animesh Kumar Dubey
 */

import { reconnectDelay } from './backoff.js';
import { mulberry32, seededBytes, SimClock } from './clock.js';
import { b64, ed25519, sign } from './crypto.js';
import { DeliveryBuffer } from './delivery.js';
import { Account } from './identity.js';
import { percentile } from './metrics.js';
import { hash32, HashRing } from './partitioning.js';
import { dmId, MessengerServer } from './service.js';

const S = 1000;

export const WORKLOAD = Object.freeze({
  seed: 2027,
  users: 1_500,
  devicesPerUser: [[1, 0.68], [2, 0.25], [3, 0.07]],
  onlineAtStart: 0.65,
  pushReachable: 0.75,
  offlineComeBackWithinSec: 480,
  senderKeyAlreadyShared: 0.95,
  groups: { count: 150, small: [3, 8, 0.7], medium: [9, 40, 0.26], large: [41, 128, 0.04], hot: 1_024, hotShare: 0.005 },
  groupShare: 0.55,
  rate: { baseline: 10, spike: 80, spikeAtSec: 30, holdSec: 60, decaySec: 90 },
  durationSec: 240,
  endSec: 600,
  gateways: 8,
  acceptPerSec: 3,
  rejectCost: 0.3,
  sequencerShards: 8,
  inboxShards: 8,
  oneWayMedianMs: 40,
  oneWaySigma: 0.5,
  uplinkBytesPerSec: 250_000,
  encryptMsPerCopy: 0.05,
  sequencerMsPerSend: 0.1,
  sequencerMsPerCopy: 0.004,
  gatewayMsPerEntry: 0.08,
  pushMedianMs: 1_500,
  pushSigma: 0.8,
  sendResponseLoss: 0.005,
  ackLoss: 0.01,
  resendAfterMs: 2_000,
  redeliverAfterMs: 5_000,
  crash: { gateway: 'gw-0', atSec: 45 },
  bodies: { pairwise: 120, shared: 150, skdm: 210 },
});

export const CONFIGS = Object.freeze([
  { name: 'sender keys, healthy', groupMode: 'sender-keys', crash: false, reconnect: 'full-jitter' },
  { name: 'pairwise group fan-out', groupMode: 'pairwise', crash: false, reconnect: 'full-jitter' },
  { name: 'gateway crash, fixed 1 s reconnect', groupMode: 'sender-keys', crash: true, reconnect: 'fixed' },
  { name: 'gateway crash, full-jitter reconnect', groupMode: 'sender-keys', crash: true, reconnect: 'full-jitter' },
]);

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;
const r3 = (x) => Math.round(x * 1000) / 1000;

/** Standard normal from two uniforms (Box-Muller). */
function normal(rand) {
  const u = Math.max(rand(), 1e-12);
  return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * rand());
}

/** A device's public keys and its signed pre-key: the server refuses anything that does not verify. */
function deviceKeys(bytes) {
  const signing = ed25519(bytes(32));
  const pub = bytes(32);
  return { ik: b64(bytes(32)), sk: b64(signing.pub), signedPreKey: { id: 1, pub: b64(pub), sig: b64(sign(signing.priv, pub)) } };
}

const lists = new Map();

/** Signed device lists for the population (made once, reused by every configuration). */
function population(w) {
  const key = `${w.seed}|${w.users}`;
  if (lists.has(key)) return lists.get(key);
  const rand = mulberry32(w.seed);
  const bytes = seededBytes(`pop-${w.seed}`);
  const users = [];
  let n = 0;
  for (let i = 0; i < w.users; i++) {
    const userId = `u${i}`;
    let x = rand();
    let count = 1;
    for (const [c, p] of w.devicesPerUser) {
      if (x < p) {
        count = c;
        break;
      }
      x -= p;
    }
    const devices = Array.from({ length: count }, () => ({ deviceId: `${userId}.${(n++).toString(16).padStart(8, '0')}`, ...deviceKeys(bytes) }));
    const list = new Account(userId, bytes).signList(devices);
    users.push({ userId, list, devices });
  }
  lists.set(key, users);
  return users;
}

/** Group membership: sizes from the workload's mix, members at random. */
function makeGroups(w, rand) {
  const g = w.groups;
  const out = [];
  const pickSize = () => {
    let x = rand();
    for (const [lo, hi, p] of [g.small, g.medium, g.large]) {
      if (x < p) return lo + Math.floor(rand() * (hi - lo + 1));
      x -= p;
    }
    return g.small[0];
  };
  for (let i = 0; i < g.count; i++) {
    const size = i === 0 ? g.hot : pickSize();
    const members = new Set();
    while (members.size < size) members.add(`u${Math.floor(rand() * w.users)}`);
    out.push({ groupId: `grp${i}`, members: [...members] });
  }
  return out;
}

/**
 * Runs one configuration.
 * @param {object} config one of CONFIGS
 * @param {object} [workload]
 */
export function runSim(config, workload = WORKLOAD) {
  const w = workload;
  const clock = new SimClock(0);
  // Three random streams, so every configuration sees the same users, groups and messages.
  const rand = mulberry32(w.seed + 1); // workload: who sends what, when
  const nrand = mulberry32(w.seed + 2); // network: delays and losses
  const jrand = mulberry32(w.seed + 3); // reconnect jitter
  const oneWay = () => w.oneWayMedianMs * Math.exp(w.oneWaySigma * normal(nrand));
  const server = new MessengerServer({
    clock, rand: seededBytes(`srv-${w.seed}`), inboxShards: w.inboxShards, gateways: w.gateways, rejectCost: w.rejectCost, leaseMs: 10_000,
    onWake: (deviceId) => onWake(deviceId),
  });
  const seqRing = new HashRing(Array.from({ length: w.sequencerShards }, (_, i) => `seq-${i}`));
  const seqFree = new Map(seqRing.shards.map((s) => [s, 0]));
  const seqBusy = new Map(seqRing.shards.map((s) => [s, 0]));
  const gwFree = new Map();

  // --- population -------------------------------------------------------
  const devices = new Map();
  const byUser = new Map();
  for (const u of population(w)) {
    for (const { deviceId: id, signedPreKey } of u.devices) {
      server.directory.register({ deviceList: u.list, deviceId: id, signedPreKey });
      const d = { id, user: u.userId, conn: null, connecting: false, attempt: 0, fetchPending: false, inflight: new Set(), buffers: new Map(), connectedAt: Infinity, droppedAt: null, lastDropAt: null, wakeAt: null, onlineIdx: -1, asleep: false };
      devices.set(id, d);
    }
    byUser.set(u.userId, u.devices.map((x) => devices.get(x.deviceId)));
  }
  const groups = makeGroups(w, rand);
  const groupConvs = groups.map((g) => server.createGroup(byUser.get(g.members[0])[0].id, g).conversationId);
  const groupWeights = [];
  let gw = 0;
  for (const [i, g] of groups.entries()) groupWeights.push((gw += i === 0 ? 0 : Math.sqrt(g.members.length)));

  const stats = {
    messages: 0, groupMessages: 0, sendRetries: 0, deduped: 0, delivered: 0, expected: 0, outOfOrder: 0, duplicatesDropped: 0, skippedNoSender: 0,
    lostAcks: 0, handshakesRejected: 0, reconnected: 0, dropped: 0, wakeConnects: 0, uploadBytes: 0, encryptions: 0, receipts: 0, maxInbox: 0, maxHeld: 0,
  };
  const lat = [];
  const latOnline = [];
  const latLate = [];
  const latCrash = [];
  const reconnectTimes = [];
  const sendStart = new Map();
  const timeline = [];

  const online = [];
  const addOnline = (d) => {
    d.onlineIdx = online.length;
    online.push(d);
  };
  const removeOnline = (d) => {
    if (d.onlineIdx < 0) return;
    const last = online.pop();
    if (last !== d) {
      online[d.onlineIdx] = last;
      last.onlineIdx = d.onlineIdx;
    }
    d.onlineIdx = -1;
  };

  // --- connections -------------------------------------------------------
  function attemptConnect(d) {
    if (d.conn) return;
    const r = server.connect(d.id, { notify: () => scheduleFetch(d), onClose: () => dropped(d) });
    if (!r.ok) {
      stats.handshakesRejected++;
      clock.after(reconnectDelay(config.reconnect, d.attempt++, jrand), () => attemptConnect(d));
      return;
    }
    d.conn = { gatewayId: r.gatewayId, epoch: r.epoch };
    d.connecting = false;
    d.attempt = 0;
    d.connectedAt = clock.now();
    if (d.droppedAt !== null) {
      reconnectTimes.push(clock.now() - d.droppedAt);
      stats.reconnected++;
      d.droppedAt = null;
    }
    addOnline(d);
    scheduleFetch(d);
  }

  function connect(d) {
    if (d.conn || d.connecting) return;
    d.connecting = true;
    attemptConnect(d);
  }

  function dropped(d) {
    d.conn = null;
    d.connecting = true;
    d.droppedAt = clock.now();
    d.lastDropAt = clock.now();
    d.connectedAt = Infinity;
    for (const id of d.inflight) d.inflight.delete(id);
    stats.dropped++;
    removeOnline(d);
    clock.after(reconnectDelay(config.reconnect, d.attempt++, jrand), () => attemptConnect(d));
  }

  function onWake(deviceId) {
    const d = devices.get(deviceId);
    if (!d || d.conn || d.connecting || !d.asleep || d.wakeAt !== null) return;
    d.wakeAt = clock.now() + w.pushMedianMs * Math.exp(w.pushSigma * normal(nrand));
    clock.after(d.wakeAt - clock.now(), () => {
      d.wakeAt = null;
      if (!d.conn) {
        stats.wakeConnects++;
        connect(d);
      }
    });
  }

  // --- receiving ---------------------------------------------------------
  function scheduleFetch(d) {
    if (!d.conn || d.fetchPending) return;
    d.fetchPending = true;
    clock.after(1, () => doFetch(d));
  }

  function doFetch(d) {
    d.fetchPending = false;
    if (!d.conn) return;
    const raw = server.fetch(d.id, 1_000);
    const entries = raw.filter((e) => !d.inflight.has(e.id));
    if (entries.length === 0) return;
    const more = raw.length === 1_000;
    for (const e of entries) d.inflight.add(e.id);
    const g = d.conn.gatewayId;
    const start = Math.max(clock.now(), gwFree.get(g) ?? 0);
    gwFree.set(g, start + entries.length * w.gatewayMsPerEntry);
    const { epoch } = d.conn;
    clock.after(gwFree.get(g) - clock.now() + oneWay(), () => {
      receive(d, entries, g, epoch);
      if (more) clock.after(2 * w.oneWayMedianMs, () => scheduleFetch(d));
    });
  }

  function receive(d, entries, g, epoch) {
    if (!d.conn || d.conn.gatewayId !== g || d.conn.epoch !== epoch) {
      for (const e of entries) d.inflight.delete(e.id); // lost with the connection; fetched again later
      return;
    }
    const now = clock.now();
    const ack = [];
    for (const e of entries) {
      if (e.type === 'receipt') stats.receipts++;
      else {
        let b = d.buffers.get(e.conversationId);
        if (!b) {
          b = new DeliveryBuffer();
          d.buffers.set(e.conversationId, b);
        }
        const dup = b.stats.duplicates;
        for (const x of b.offer(e)) delivered(d, x, now);
        if (b.stats.duplicates > dup) stats.duplicatesDropped++;
        stats.maxHeld = Math.max(stats.maxHeld, b.held);
      }
      if (nrand() < w.ackLoss) {
        stats.lostAcks++;
        d.inflight.delete(e.id);
        clock.after(w.redeliverAfterMs, () => scheduleFetch(d));
      } else ack.push(e.id);
    }
    clock.after(oneWay(), () => {
      if (d.conn && d.conn.epoch === epoch) server.ack(d.id, ack);
      for (const id of ack) d.inflight.delete(id);
    });
  }

  function delivered(d, e, now) {
    const last = d.lastSeen?.get(e.conversationId) ?? 0;
    if (e.seq <= last) stats.outOfOrder++;
    (d.lastSeen ??= new Map()).set(e.conversationId, e.seq);
    if (e.ownSend) return;
    if (e.type !== 'message') return;
    stats.delivered++;
    const t0 = sendStart.get(`${e.conversationId}|${e.seq}`);
    const ms = now - t0;
    lat.push(ms);
    if (d.connectedAt <= e.serverTs) latOnline.push(ms);
    else latLate.push(ms);
    if (d.lastDropAt !== null && e.serverTs >= d.lastDropAt && e.serverTs < d.connectedAt) latCrash.push(ms);
  }

  // --- sending -----------------------------------------------------------
  const B = {
    pairwise: b64(Buffer.alloc(w.bodies.pairwise, 7)),
    shared: b64(Buffer.alloc(w.bodies.shared, 8)),
    skdm: b64(Buffer.alloc(w.bodies.skdm, 9)),
  };
  const distributed = new Set();
  const undistributed = new Set();
  let msgN = 0;

  function pickGroup() {
    if (rand() < w.groups.hotShare) return 0;
    const x = rand() * gw;
    let lo = 0;
    let hi = groupWeights.length - 1;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (groupWeights[mid] < x) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  function sendOne() {
    let sender = null;
    let conversationId;
    const isGroup = rand() < w.groupShare;
    if (isGroup) {
      const gi = pickGroup();
      conversationId = groupConvs[gi];
      const members = groups[gi].members;
      for (let i = 0; i < 6 && !sender; i++) sender = byUser.get(members[Math.floor(rand() * members.length)]).find((x) => x.conn) ?? null;
    } else if (online.length) {
      sender = online[Math.floor(rand() * online.length)];
      let other;
      do other = `u${Math.floor(rand() * w.users)}`;
      while (other === sender.user);
      conversationId = dmId(sender.user, other);
    }
    if (!sender) {
      stats.skippedNoSender++;
      return;
    }
    const t0 = clock.now();
    const c = server.conversation(conversationId);
    const recipients = server.recipientDevices(c, sender.id);
    let env;
    let encryptions;
    if (isGroup && config.groupMode === 'sender-keys') {
      // Sender keys live for months: most senders distributed theirs long before tonight.
      const k = `${conversationId}|${sender.id}`;
      if (!distributed.has(k) && !undistributed.has(k)) ((hash32(k) % 1000) / 1000 < w.senderKeyAlreadyShared ? distributed : undistributed).add(k);
      const first = !distributed.has(k);
      env = { conversationId, clientMsgId: `m${++msgN}`, shared: B.shared, devices: recipients.map((deviceId) => (first ? { deviceId, body: B.skdm } : { deviceId })) };
      encryptions = 1 + (first ? recipients.length : 0);
      distributed.add(k);
      undistributed.delete(k);
    } else {
      env = { conversationId, clientMsgId: `m${++msgN}`, devices: recipients.map((deviceId) => ({ deviceId, body: B.pairwise })) };
      encryptions = recipients.length;
    }
    const bytes = (env.shared ? w.bodies.shared : 0) + env.devices.reduce((t, x) => t + (x.body === B.skdm ? w.bodies.skdm : x.body ? w.bodies.pairwise : 0), 0) + 40 * env.devices.length;
    stats.uploadBytes += bytes;
    stats.encryptions += encryptions;
    const arrive = t0 + encryptions * w.encryptMsPerCopy + (bytes / w.uplinkBytesPerSec) * S + oneWay();
    const shard = seqRing.owner(conversationId);
    const start = Math.max(arrive, seqFree.get(shard));
    const cost = w.sequencerMsPerSend + w.sequencerMsPerCopy * recipients.length;
    seqFree.set(shard, start + cost);
    seqBusy.set(shard, seqBusy.get(shard) + cost);
    const attempt = (n) => {
      const r = server.send(sender.id, env);
      if (r.deduped) stats.deduped++;
      else {
        stats.messages++;
        if (isGroup) stats.groupMessages++;
        stats.expected += recipients.length;
        sendStart.set(`${conversationId}|${r.seq}`, t0);
      }
      if (nrand() < w.sendResponseLoss && n < 3) {
        stats.sendRetries++;
        clock.after(w.resendAfterMs, () => attempt(n + 1)); // same envelope, same clientMsgId
        return;
      }
      clock.after(oneWay(), () => {
        let b = sender.buffers.get(conversationId);
        if (!b) {
          b = new DeliveryBuffer();
          sender.buffers.set(conversationId, b);
        }
        for (const x of b.offer({ seq: r.seq, prev: r.prev, ownSend: true, conversationId })) delivered(sender, x, clock.now());
      });
    };
    clock.after(start + cost - clock.now(), () => attempt(0));
  }

  const rateAt = (sec) => {
    const r = w.rate;
    if (sec < r.spikeAtSec) return r.baseline;
    if (sec < r.spikeAtSec + r.holdSec) return r.spike;
    const into = sec - r.spikeAtSec - r.holdSec;
    if (into < r.decaySec) return r.spike + (r.baseline * 2 - r.spike) * (into / r.decaySec);
    return r.baseline;
  };

  function arrival() {
    if (clock.now() >= w.durationSec * S) return;
    sendOne();
    clock.after((-Math.log(1 - rand()) / rateAt(clock.now() / S)) * S, arrival);
  }

  // --- start state ------------------------------------------------------
  // Groups existed before tonight: every device has already fetched their creation.
  for (const d of devices.values()) {
    const entries = server.fetch(d.id, 1_000);
    for (const e of entries) {
      let b = d.buffers.get(e.conversationId);
      if (!b) {
        b = new DeliveryBuffer();
        d.buffers.set(e.conversationId, b);
      }
      b.offer(e);
    }
    server.ack(d.id, entries.map((e) => e.id));
  }
  for (const [i, g] of groups.entries()) {
    const creator = byUser.get(g.members[0])[0];
    const b = new DeliveryBuffer();
    b.offer({ seq: 1, prev: 0 });
    creator.buffers.set(groupConvs[i], b);
    (creator.lastSeen ??= new Map()).set(groupConvs[i], 1);
  }
  server.push.pending.clear(); // set-up wake-ups are not tonight's
  const base = { entries: server.inbox.stats.written, receipts: server.stats.receiptsRouted, wakes: server.push.stats.sent, coalesced: server.push.stats.coalesced };
  for (const d of devices.values()) {
    if (rand() < w.onlineAtStart) connect(d);
    else {
      d.asleep = rand() < w.pushReachable;
      clock.after(rand() * w.offlineComeBackWithinSec * S, () => connect(d));
    }
  }
  for (const g of server.gateways.gateways.values()) {
    g.acceptPerSec = w.acceptPerSec;
    g.tokens = w.acceptPerSec;
    g.refilledAt = 0;
  }
  if (config.crash) clock.after(w.crash.atSec * S, () => server.gateways.crash(w.crash.gateway));
  clock.after(0, arrival);
  for (let t = 10; t <= w.durationSec + 60; t += 10) {
    clock.after(t * S, () => {
      timeline.push({ t, connected: online.length, inbox: server.inbox.stats.depth, accepted: stats.messages, rejected: stats.handshakesRejected });
    });
  }
  // Sample the inbox depth every second.
  for (let t = 1; t <= w.endSec; t++) clock.after(t * S, () => (stats.maxInbox = Math.max(stats.maxInbox, server.inbox.stats.depth)));
  clock.run(w.endSec * S);

  // --- checks and results ------------------------------------------------
  let notConnected = 0;
  for (const d of devices.values()) if (!d.conn) notConnected++;
  const leftInInbox = server.inbox.stats.depth;
  const entriesWritten = server.inbox.stats.written - base.entries;
  const receiptEntries = server.stats.receiptsRouted - base.receipts;
  const shardLoad = [...seqBusy.values()];
  const meanLoad = shardLoad.reduce((a, b) => a + b, 0) / shardLoad.length;
  reconnectTimes.sort((a, b) => a - b);
  return {
    config: config.name,
    messages: stats.messages,
    groupShare: r2(stats.groupMessages / Math.max(1, stats.messages)),
    peakPerSec: w.rate.spike,
    deliveries: stats.delivered,
    expected: stats.expected,
    missing: stats.expected - stats.delivered,
    outOfOrder: stats.outOfOrder,
    duplicatesDropped: stats.duplicatesDropped,
    sendRetries: stats.sendRetries,
    dedupedSends: stats.deduped,
    lostAcks: stats.lostAcks,
    entriesWritten,
    receiptShare: r2(receiptEntries / Math.max(1, entriesWritten)),
    uploadMB: r2(stats.uploadBytes / 1e6),
    encryptionsPerMessage: r1(stats.encryptions / Math.max(1, stats.messages)),
    p50Ms: Math.round(percentile(lat, 50)),
    p95Ms: Math.round(percentile(lat, 95)),
    p99Ms: Math.round(percentile(lat, 99)),
    onlineP50Ms: Math.round(percentile(latOnline, 50)),
    onlineP95Ms: Math.round(percentile(latOnline, 95)),
    onlineP99Ms: Math.round(percentile(latOnline, 99)),
    lateP50Ms: Math.round(percentile(latLate, 50)),
    crashDelayed: latCrash.length,
    crashDelayedP50Ms: Math.round(percentile(latCrash, 50)),
    crashDelayedP99Ms: Math.round(percentile(latCrash, 99)),
    lateShare: r3(latLate.length / Math.max(1, lat.length)),
    maxInboxEntries: stats.maxInbox,
    maxHeldBehindGap: stats.maxHeld,
    wakes: server.push.stats.sent - base.wakes,
    wakesCoalesced: server.push.stats.coalesced - base.coalesced,
    dropped: stats.dropped,
    handshakesRejected: stats.handshakesRejected,
    reconnectP50Sec: reconnectTimes.length ? r1(percentile(reconnectTimes, 50) / S) : null,
    reconnectP99Sec: reconnectTimes.length ? r1(percentile(reconnectTimes, 99) / S) : null,
    sequencerMaxOverMean: r2(Math.max(...shardLoad) / meanLoad),
    notConnectedAtEnd: notConnected,
    leftInInbox,
    timeline,
  };
}

/** Every configuration, plus the workload, for the golden file. */
export function runAll(workload = WORKLOAD) {
  const w = workload;
  const pop = population(w);
  const devices = pop.reduce((t, u) => t + u.devices.length, 0);
  return {
    workload: {
      users: w.users, devices, devicesPerUser: r2(devices / w.users), groups: w.groups.count, hotGroup: w.groups.hot, groupShare: w.groupShare,
      baselinePerSec: w.rate.baseline, spikePerSec: w.rate.spike, spikeAtSec: w.rate.spikeAtSec, holdSec: w.rate.holdSec, decaySec: w.rate.decaySec,
      durationSec: w.durationSec, endSec: w.endSec, onlineAtStart: w.onlineAtStart, gateways: w.gateways, acceptPerSec: w.acceptPerSec,
      sequencerShards: w.sequencerShards, inboxShards: w.inboxShards, oneWayMedianMs: w.oneWayMedianMs, uplinkBytesPerSec: w.uplinkBytesPerSec,
      sendResponseLoss: w.sendResponseLoss, ackLoss: w.ackLoss, crash: w.crash, seed: w.seed,
    },
    results: CONFIGS.map((c) => runSim(c, w)),
  };
}
