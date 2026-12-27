/**
 * Deterministic scenarios for the "running it at scale" part of the lesson.
 * scenarios.js adds them to `all()`, so `make golden` writes them to
 * tests/regression/golden and the golden regression test re-checks them.
 * Manual clocks, fixed seeds, no sockets, no wall-clock time.
 * @module scaled-scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { scaleEstimate } from '../src/capacity.js';
import { ManualClock } from '../src/clock.js';
import { DeviceClient, OutgoingQueue } from '../src/device.js';
import { DeliveryService, LARGE_GROUP_THRESHOLD, fanoutCost } from '../src/fanout.js';
import { Gateway, Router, SessionRegistry } from '../src/gateway.js';
import { HashRing, PartitionedMessageStore, StaleEpochError, fnv1a32 } from '../src/partitioning.js';
import { HeartbeatCoalescer, LazyPresence, applyBatch } from '../src/presence-scale.js';
import { PresenceTracker } from '../src/presence.js';
import { ReadAggregator } from '../src/receipt-aggregation.js';
import { mulberry32, runAll } from '../src/simulation.js';

const START = Date.UTC(2026, 11, 1);
const pct = (x) => Math.round(x * 1000) / 10;

/** Spread of conversations over partitions, rebalancing, and a hot group. */
export function partitioningScenario() {
  const convs = Array.from({ length: 10_000 }, (_, i) => `c${i}`);
  const spread = (vnodes) => {
    const ring = new HashRing(Array.from({ length: 8 }, (_, i) => `p${i}`), { vnodes });
    const counts = new Map();
    for (const c of convs) counts.set(ring.owner(c), (counts.get(ring.owner(c)) ?? 0) + 1);
    return { vnodes, maxOverMeanPct: pct(Math.max(...counts.values()) / (convs.length / 8)) };
  };

  const store = new PartitionedMessageStore({ partitions: 8, clock: new ManualClock(START) });
  for (const c of convs) store.append(c, 'u', { body: 'x', clientMsgId: '1' });
  const add = store.addPartition('p8');
  const modulo = convs.filter((c) => fnv1a32(c) % 8 !== fnv1a32(c) % 9).length;

  // A hot group: 30% of 20,000 messages go to one conversation.
  const rand = mulberry32(7);
  const hot = (pin) => {
    const s = new PartitionedMessageStore({ partitions: 8, clock: new ManualClock(START) });
    if (pin) s.pin('hot', 'p-hot');
    for (let i = 0; i < 20_000; i++) {
      const conv = rand() < 0.3 ? 'hot' : convs[Math.floor(rand() * 2000)];
      s.append(conv, 'u', { body: 'x', clientMsgId: String(i) });
    }
    const byPart = s.appendsByPartition();
    const hotPart = s.partitionOf('hot');
    const neighbours = Object.entries(s.conversationsByPartition()).find(([p]) => p === hotPart)[1] - 1;
    return { hotPartition: hotPart, hotPartitionAppends: byPart[hotPart], conversationsSharingIt: neighbours, maxOtherPartitionAppends: Math.max(...Object.entries(byPart).filter(([p]) => p !== hotPart).map(([, n]) => n)) };
  };
  return {
    conversations: convs.length,
    spread: [spread(1), spread(64), spread(256)],
    addPartition: { ...add, idealPct: pct(1 / 9) },
    moduloMovedPct: pct(modulo / convs.length),
    hotConversation: { unpinned: hot(false), pinned: hot(true) },
  };
}

/** Read-your-writes and fencing, and what goes wrong without them. */
export function consistencyScenario() {
  const store = new PartitionedMessageStore({ partitions: 2, clock: new ManualClock(START) });
  for (let i = 1; i <= 3; i++) store.append('g1', 'ana', { body: `m${i}`, clientMsgId: `a${i}` });
  store.replicate();
  const sent = store.append('g1', 'ana', { body: 'm4', clientMsgId: 'a4' }).message;
  const plainFollower = store.read('g1', { replica: 'follower' });
  const withToken = store.read('g1', { replica: 'follower', minSeq: sent.seq });

  const pid = store.partitionOf('g1');
  const zombie = store.leaderHandle(pid);
  store.failover(pid);
  let fenced = null;
  try {
    zombie.append('g1', 'bob', { body: 'from the old leader', clientMsgId: 'b1' });
  } catch (err) {
    fenced = err instanceof StaleEpochError ? err.message : String(err);
  }
  const unfenced = zombie.append('g1', 'bob', { body: 'from the old leader', clientMsgId: 'b1' }, { unfenced: true }).message;
  const fresh = store.append('g1', 'cara', { body: 'from the new leader', clientMsgId: 'c1' }).message;
  return {
    followerReadAfterOwnWrite: { lastSeqSeen: plainFollower.lastSeq, servedBy: plainFollower.servedBy, ownMessageMissing: plainFollower.lastSeq < sent.seq },
    withMinSeqToken: { lastSeqSeen: withToken.lastSeq, servedBy: withToken.servedBy },
    afterFailover: { epoch: store.epochOf(pid), staleWriteRejected: fenced },
    withoutFencing: { zombieSeq: unfenced.seq, newLeaderSeq: fresh.seq, sameSeqTwoMessages: unfenced.seq === fresh.seq && unfenced.body !== fresh.body },
  };
}

/** Three gateways, one dies with devices on it; nothing lost, duplicates dropped. */
export function gatewayFailoverScenario() {
  const clock = new ManualClock(START);
  const registry = new SessionRegistry();
  const gateways = new Map(['gA', 'gB', 'gC'].map((id) => [id, new Gateway(id, { registry })]));
  const router = new Router({ registry, gateways });
  const store = new PartitionedMessageStore({ partitions: 4, clock });
  const service = new DeliveryService({ store, router, threshold: 3 });
  service.createConversation('dm:ana:bob', ['ana', 'bob']);
  service.createConversation('team', ['ana', 'bob', 'cara', 'dan']); // 4 > 3: fan-out on read
  const users = ['ana', 'bob', 'cara', 'dan'];
  const clients = new Map(users.map((u) => [u, new DeviceClient(u, `${u}.phone`)]));
  const sink = (u) => ({ send: (e) => clients.get(u).receive(e.data), close() {} });
  const home = { ana: 'gA', bob: 'gB', cara: 'gB', dan: 'gC' };
  for (const u of users) gateways.get(home[u]).connect(u, `${u}.phone`, sink(u));
  const outbox = new OutgoingQueue('ana.phone', { session: 's1' });
  const send = (user, conv, body) => {
    const item = user === 'ana' ? outbox.enqueue(conv, body) : { conversationId: conv, body, clientMsgId: `${user}-${body}` };
    const r = service.send(user, `${user}.phone`, conv, item);
    clients.get(user).receive(r.message);
    if (user === 'ana') outbox.ack(item.clientMsgId);
    return { item, r };
  };
  const log = [];
  send('ana', 'dm:ana:bob', 'hi bob');
  send('ana', 'team', 'standup at 10');
  const lost = gateways.get('gB').crash(); // bob and cara lose their connection
  log.push(`gB crashed: ${lost.map((d) => d.user).join(', ')} disconnected`);
  const during = send('ana', 'team', 'agenda attached');
  log.push(`push during the outage: delivered ${during.r.route.delivered}, failed ${during.r.route.failed} (gB still in the registry)`);
  const dropped = registry.dropGateway('gB');
  log.push(`health check: ${dropped} sessions on gB removed`);
  const after = send('dan', 'team', 'ok');
  log.push(`push after the health check: delivered ${after.r.route.delivered}, offline ${after.r.route.offlineUsers.join(', ')}`);
  // A send whose acknowledgement is lost: stored, then retried with the same id.
  const lostAck = outbox.enqueue('dm:ana:bob', 'did you see it?');
  service.send('ana', 'ana.phone', 'dm:ana:bob', lostAck);
  const retried = service.send('ana', 'ana.phone', 'dm:ana:bob', lostAck);
  clients.get('ana').receive(retried.message);
  outbox.ack(lostAck.clientMsgId);
  log.push(`retry of ${lostAck.clientMsgId}: duplicate=${retried.duplicate}, seq ${retried.message.seq}`);
  // Bob and Cara reconnect to gC: register first, then resume from their cursors.
  for (const u of ['bob', 'cara']) {
    const c = clients.get(u);
    gateways.get('gC').connect(u, `${u}.phone`, sink(u));
    const r = service.resume(u, { inboxCursor: c.inboxCursor, cursors: c.cursors() });
    for (const m of r.messages) c.receive(m);
    c.inboxCursor = r.inboxCursor;
    log.push(`${u} resumed on gC: ${r.messages.length} messages in ${r.reads} reads (${r.conversations.join(', ')})`);
  }
  // A replay that overlaps live pushes: bob resumes again from an old cursor.
  const replay = service.resume('bob', { inboxCursor: 0, cursors: {} });
  for (const m of replay.messages) clients.get('bob').receive(m);
  log.push(`bob replayed from 0 again: ${replay.messages.length} messages, all dropped as duplicates`);
  const final = Object.fromEntries(users.map((u) => {
    const c = clients.get(u);
    return [u, { dm: c.cursor('dm:ana:bob'), team: c.cursor('team'), duplicatesDropped: c.stats.duplicates }];
  }));
  return {
    log,
    devices: final,
    storedTeam: store.lastSeq('team'),
    storedDm: store.lastSeq('dm:ana:bob'),
    registryOn: Object.fromEntries(['gA', 'gB', 'gC'].map((g) => [g, registry.countOn(g)])),
    unackedAtEnd: outbox.size,
  };
}

/** Write vs read fan-out costs by group size. */
export function fanoutScenario() {
  const rows = [
    { members: 2, messagesPerDay: 4 },
    { members: 8, messagesPerDay: 10 },
    { members: 50, messagesPerDay: 12 },
    { members: 100, messagesPerDay: 40 },
    { members: 1_000, messagesPerDay: 2_000 },
    { members: 10_000, messagesPerDay: 10_000 },
  ].map((r) => fanoutCost({ ...r, syncsPerMemberPerDay: 20 }));
  return { threshold: LARGE_GROUP_THRESHOLD, syncsPerMemberPerDay: 20, readWeight: 5, rows };
}

/** Read receipts in a 1,000-member group: naive, per sender, aggregated. */
export function receiptsAtScaleScenario() {
  const clock = new ManualClock(START);
  const agg = new ReadAggregator({ clock, flushIntervalMs: 1000 });
  const members = Array.from({ length: 1000 }, (_, i) => `m${i}`);
  const senders = members.slice(0, 5); // m0..m4 sent seq 1..5
  agg.track('big', members);
  const rand = mulberry32(11);
  const reads = members.map((user) => ({ user, at: Math.floor(rand() * 60_000) })).sort((a, b) => a.at - b.at || (a.user < b.user ? -1 : 1));
  let naive = 0;
  let perSender = 0;
  let aggregatedDeliveries = 0;
  const timeline = [];
  let i = 0;
  for (let t = 1000; t <= 60_000; t += 1000) {
    while (i < reads.length && reads[i].at < t) {
      const { user, at } = reads[i++];
      clock.set(START + at);
      agg.markRead('big', user, 5);
      naive += members.length - 1; // every other member hears about every move
      perSender += senders.filter((s) => s !== user).length; // each sender of seq 1..5, at once
    }
    clock.set(START + t);
    for (const e of agg.maybeFlush()) {
      const interested = new Set(e.counts.map((c) => senders[c.seq - 1]));
      aggregatedDeliveries += interested.size;
    }
    if (t % 10_000 === 0) timeline.push({ atSec: t / 1000, readBySeq5: agg.readCount('big', 5) });
  }
  return {
    members: members.length,
    messages: 5,
    readers: reads.length,
    windowSec: 60,
    events: { naiveEveryMemberEveryRead: naive, perSenderEveryRead: perSender, aggregatedEverySecond: aggregatedDeliveries },
    flushes: agg.stats.flushes,
    timeline,
  };
}

/** Heartbeat coalescing, lazy presence, and the grace period on a restart. */
export function presenceAtScaleScenario() {
  // 1. A gateway with 10,000 connections, heartbeat every 10 s, for 60 s.
  const coalescer = new HeartbeatCoalescer('g0');
  const rand = mulberry32(5);
  const phase = Array.from({ length: 10_000 }, () => Math.floor(rand() * 10_000));
  let batches = 0;
  for (let t = 1000; t <= 60_000; t += 1000) {
    phase.forEach((p, d) => {
      // Beats in (t - 1000, t]: one per 10 s per connection.
      for (let b = p; b <= t; b += 10_000) if (b > t - 1000) coalescer.beat(`u${d}`, 'phone');
    });
    if (coalescer.flush()) batches++;
  }

  // 2. Lazy vs eager: 2,000 users, 200 contacts each, 20 visible per online device.
  const users = Array.from({ length: 2000 }, (_, i) => `u${i}`);
  const contacts = new Map(users.map((u) => [u, new Set()]));
  const r2 = mulberry32(6);
  for (const u of users) {
    while (contacts.get(u).size < 200) {
      const o = users[Math.floor(r2() * users.length)];
      if (o !== u) contacts.get(u).add(o);
    }
  }
  const online = new Set(users.filter(() => r2() < 0.3));
  const lazy = new LazyPresence();
  for (const u of online) lazy.subscribe(u, [...contacts.get(u)].slice(0, 20));
  const flips = users.slice(0, 100);
  let eager = 0;
  for (const u of flips) {
    // Eager: every online user who has u as a contact.
    for (const o of online) if (contacts.get(o).has(u)) eager++;
    lazy.publish(u);
  }

  // 3. A gateway with 1,000 users restarts; half are back after 2.5 s, half after 6.5 s,
  // and from then on they heartbeat every 2 s again.
  const restart = (timeoutMs) => {
    const clock = new ManualClock(START);
    const tracker = new PresenceTracker({ clock, timeoutMs });
    const ids = Array.from({ length: 1000 }, (_, i) => `r${i}`);
    const batch = { entries: ids.map((u) => ({ user: u, device: 'phone' })) };
    applyBatch(tracker, batch);
    const halves = [{ backAt: 2500, entries: batch.entries.slice(0, 500) }, { backAt: 6500, entries: batch.entries.slice(500) }];
    let offline = 0;
    let backOnline = 0;
    for (let t = 500; t <= 10_000; t += 500) {
      clock.set(START + t);
      for (const { backAt, entries } of halves) {
        if (t >= backAt && (t - backAt) % 2000 === 0) backOnline += applyBatch(tracker, { entries }).length;
      }
      offline += tracker.sweep().length;
    }
    return { timeoutMs, offlineFlips: offline, onlineFlips: backOnline };
  };
  return {
    coalescing: { connections: 10_000, seconds: 60, heartbeats: coalescer.stats.beats, batchesToPresence: batches },
    lazyVsEager: { users: users.length, contactsEach: 200, onlineFraction: 0.3, visiblePerDevice: 20, flips: flips.length, eagerNotifications: eager, lazyNotifications: lazy.stats.notifications },
    gatewayRestart: [restart(5_000), restart(30_000)],
  };
}

/** All scaled golden files: name -> value. */
export async function scaledAll() {
  return {
    partitioning: partitioningScenario(),
    consistency: consistencyScenario(),
    gateway_failover: gatewayFailoverScenario(),
    fanout: fanoutScenario(),
    receipts_at_scale: receiptsAtScaleScenario(),
    presence_at_scale: presenceAtScaleScenario(),
    capacity_at_scale: [1, 10, 100].map((x) => scaleEstimate(x)),
    load_test: runAll(),
  };
}
