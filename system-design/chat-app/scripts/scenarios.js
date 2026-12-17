/**
 * Deterministic scenarios behind the regression golden files. The generator
 * (generate-golden.js) writes their output to tests/regression/golden and
 * the regression tests run them again and compare, so both always share
 * one script. Everything is scripted: a manual clock, counter ids, no
 * randomness and no sockets.
 * @module scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { estimate } from '../src/capacity.js';
import { ChatService } from '../src/chat.js';
import { ManualClock } from '../src/clock.js';
import { ConversationStore } from '../src/conversations.js';
import { counterIds } from '../src/errors.js';
import { PresenceTracker } from '../src/presence.js';
import { scaledAll } from './scaled-scenarios.js';

/** 2026-03-02 09:00:00 UTC, the start of every scenario. */
export const START_MS = Date.UTC(2026, 2, 2, 9, 0, 0);

/**
 * A chat service on a manual clock with predictable group ids.
 * @returns {{app: ChatService, clock: ManualClock}}
 */
export function makeChat() {
  const clock = new ManualClock(START_MS);
  const app = new ChatService({
    clock,
    conversations: new ConversationStore({ clock, ids: counterIds('g') }),
    presence: new PresenceTracker({ clock, timeoutMs: 30_000 }),
  });
  return { app, clock };
}

/** A sink that records what a device received. */
export function recorder() {
  const events = [];
  return { events, send: (e) => events.push(e), close() {} };
}

/**
 * Two people typing at once in a group, one retry after a lost ack: the
 * server's seq is the one order every member sees.
 */
export function orderingScenario() {
  const { app, clock } = makeChat();
  const g = app.createGroup('ana', { name: 'Launch', members: ['bob', 'cara'] });
  const sends = [['ana', 'a1', 'Draft is up'], ['bob', 'b1', 'Looking now'], ['ana', 'a1', 'Draft is up'],
    ['cara', 'c1', 'Same here'], ['bob', 'b2', 'Two typos on page 3'], ['ana', 'a2', 'Fixed, thanks']];
  const results = sends.map(([user, clientMsgId, body]) => {
    clock.advance(400);
    const { message, duplicate } = app.send(user, g.id, { body, clientMsgId });
    return { sender: user, clientMsgId, seq: message.seq, duplicate };
  });
  const history = app.history('cara', g.id, { limit: 50 }).messages.map((m) => [m.seq, m.sender, m.body]);
  return { conversation: g.id, sends: results, history };
}

/**
 * Receipts in a four-person group as deliveries and reads arrive: bob is
 * online (pushes count as delivered), cara syncs later, dan stays offline.
 */
export function receiptsScenario() {
  const { app, clock } = makeChat();
  const g = app.createGroup('ana', { name: 'Family', members: ['bob', 'cara', 'dan'] });
  app.connect('bob', 'phone', recorder());
  const snapshots = [];
  const snap = (step) => snapshots.push({
    step,
    messages: [1, 2, 3].filter((s) => s <= app.conversations.get(g.id).lastSeq).map((s) => {
      const r = app.receiptStatus('ana', g.id, s);
      return { seq: s, status: r.status, recipients: Object.fromEntries(r.recipients.map((x) => [x.user, x.status])) };
    }),
  });
  for (const [i, body] of ['Dinner at 7?', 'I booked the table', 'Bring the photos'].entries()) {
    clock.advance(60_000);
    app.send('ana', g.id, { body, clientMsgId: `m${i + 1}` });
  }
  snap('ana sent 3, bob online');
  app.sync('cara', 'laptop');
  snap('cara synced');
  app.markRead('bob', g.id, 3);
  app.markRead('cara', g.id, 1);
  snap('bob read 3, cara read 1');
  app.markRead('bob', g.id, 2); // late, out-of-order receipt: ignored
  app.sync('dan', 'phone');
  app.markRead('dan', g.id, 3);
  app.markRead('cara', g.id, 3);
  snap('dan synced and read all, cara read all');
  const watermarks = Object.fromEntries(['bob', 'cara', 'dan'].map((u) => [u, app.receipts.watermarks(g.id, u)]));
  return { conversation: g.id, snapshots, watermarks };
}

/** Heartbeats from two devices against a 30 s timeout. */
export function presenceScenario() {
  const { app, clock } = makeChat();
  app.openDirect('ana', 'bob');
  const rows = [];
  const script = [
    [0, 'heartbeat', 'phone'], [10_000, 'heartbeat', 'laptop'], [25_000, 'heartbeat', 'phone'], [35_000, 'sweep'],
    [40_000, 'sweep'], [54_999, 'sweep'], [55_000, 'sweep'], [70_000, 'heartbeat', 'laptop'], [75_000, 'disconnect', 'laptop'],
  ];
  for (const [t, action, device] of script) {
    clock.set(START_MS + t);
    let wentOffline = [];
    if (action === 'heartbeat') app.heartbeat('ana', device);
    else if (action === 'disconnect') app.presence.disconnect('ana', device);
    else wentOffline = app.sweepPresence();
    const s = app.presenceOf('ana');
    rows.push({ t, action: device ? `${action} ${device}` : action, online: s.online, devices: s.devices, lastSeen: s.lastSeen, wentOffline });
  }
  return { timeoutMs: 30_000, rows };
}

/**
 * bob has a phone (online, syncing in small batches) and a laptop that was
 * shut while 7 messages arrived in two conversations.
 */
export function inboxSyncScenario() {
  const { app, clock } = makeChat();
  const dm = app.openDirect('ana', 'bob');
  const g = app.createGroup('cara', { name: 'Climbing', members: ['bob', 'dan'] });
  const plan = [['ana', dm.id], ['cara', g.id], ['ana', dm.id], ['dan', g.id], ['bob', dm.id], ['cara', g.id], ['ana', dm.id]];
  plan.forEach(([user, id], i) => {
    clock.advance(1000);
    app.send(user, id, { body: `message ${i + 1}`, clientMsgId: `${user}-${i + 1}` });
  });
  const steps = [];
  const record = (device, action, result) => steps.push({
    device, action, ...result, entries: result.entries?.map((e) => [e.inboxSeq, e.conversationId, e.seq, e.sender]),
  });
  let r = app.sync('bob', 'phone', 3);
  record('phone', 'sync limit 3', r);
  record('phone', `ack ${r.nextCursor}`, app.ack('bob', 'phone', r.nextCursor));
  r = app.sync('bob', 'phone', 3);
  record('phone', 'sync limit 3', r);
  record('phone', `ack ${r.nextCursor}`, app.ack('bob', 'phone', r.nextCursor));
  record('phone', 'late ack 2 (ignored)', app.ack('bob', 'phone', 2));
  r = app.sync('bob', 'phone', 3);
  record('phone', 'sync limit 3', r);
  record('phone', `ack ${r.nextCursor}`, app.ack('bob', 'phone', r.nextCursor));
  r = app.sync('bob', 'laptop', 100);
  record('laptop', 'sync limit 100', r);
  record('laptop', 'crash before ack, sync again', app.sync('bob', 'laptop', 100));
  return { latest: app.inbox.latest('bob'), steps };
}

/**
 * End to end without HTTP: bob's phone is connected, his laptop reconnects
 * later with Last-Event-ID, ana's phone sees ticks and presence.
 */
export function serviceFlowScenario() {
  const { app, clock } = makeChat();
  const dm = app.openDirect('ana', 'bob');
  const anaPhone = recorder();
  const bobPhone = recorder();
  app.connect('ana', 'phone', anaPhone);
  app.connect('bob', 'phone', bobPhone);
  clock.advance(1000);
  app.send('ana', dm.id, { body: 'Are you coming?', clientMsgId: 'a-1' });
  clock.advance(1000);
  app.send('bob', dm.id, { body: 'Yes, 10 minutes', clientMsgId: 'b-1' });
  app.markRead('bob', dm.id, 1);
  const bobLaptop = recorder();
  const reconnect = app.connect('bob', 'laptop', bobLaptop, { lastEventId: 1 });
  app.disconnect('bob', 'phone', bobPhone);
  clock.advance(31_000);
  const offline = app.sweepPresence();
  const summary = (events) => events.map((e) => (e.event === 'message' ? `message #${e.id} seq ${e.data.seq} from ${e.data.sender}`
    : e.event === 'receipt' ? `receipt ${e.data.user} delivered ${e.data.delivered} read ${e.data.read}`
      : `presence ${e.data.user} ${e.data.online ? 'online' : 'offline'}`));
  return {
    anaPhone: summary(anaPhone.events), bobPhone: summary(bobPhone.events), bobLaptop: summary(bobLaptop.events),
    reconnect, wentOffline: offline, receipt1: app.receiptStatus('ana', dm.id, 1), receipt2: app.receiptStatus('bob', dm.id, 2),
  };
}

/** All golden files: name -> value. */
export async function all() {
  return {
    ordering: orderingScenario(),
    receipts: receiptsScenario(),
    presence: presenceScenario(),
    inbox_sync: inboxSyncScenario(),
    service_flow: serviceFlowScenario(),
    capacity: estimate(),
    ...(await scaledAll()),
  };
}
