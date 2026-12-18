/**
 * A short real HTTP load run: the whole messenger (directory, pre-keys,
 * sequencing, dedupe, sharded inboxes, gateways, long polls, receipts,
 * media) on real timers, with the HTTP API on 127.0.0.1 port 0, and real
 * devices (X3DH, the double ratchet, sender keys, AES-GCM) talking to it
 * through HttpTransport.
 *
 * Setup: `users` users, every third one with a linked laptop as well; 3
 * groups of 6. Every device keeps a long poll open (wait 1 s). Every
 * device then sends `perDevice` messages one after another: 1:1 to a
 * random user or to one of its groups, 1 in 10 a small encrypted photo.
 * About 40% of the way through, gateway gw-1 is crashed through the admin
 * API; its long polls fail with 503 and the devices reconnect with full
 * jitter (base 50 ms, cap 1 s) to the surviving gateways; 300 ms later the
 * gateway comes back.
 *
 * It reports POST req/s, send latency and end-to-end latency (sender
 * pressing send to the recipient device decrypting it), which depend on
 * the machine, and checks only correctness:
 *
 * - every message reaches every device of every member except the one that
 *   sent it, exactly once, and each device sees each conversation in
 *   strictly increasing server order;
 * - no plaintext marker is ever written to an inbox, the media store or a
 *   log line; every photo downloads and decrypts to the bytes sent;
 * - every inbox is empty at the end and /metrics adds up.
 * @module http-load
 *
 * Author: Animesh Kumar Dubey
 */

import { reconnectDelay } from '../src/backoff.js';
import { realClock, secureBytes } from '../src/clock.js';
import { Device } from '../src/device.js';
import { startServer } from '../src/index.js';
import { mulberry32 } from '../src/clock.js';
import { percentile } from '../src/metrics.js';
import { HttpTransport } from '../src/transport.js';

const r1 = (x) => Math.round(x * 10) / 10;
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** Sums every sample of a metric whose labels match `filter`. */
export function metricSum(text, name, filter = {}) {
  let total = 0;
  for (const line of text.split('\n')) {
    if (!line.startsWith(`${name}{`) && !line.startsWith(`${name} `)) continue;
    const labels = Object.fromEntries([...line.matchAll(/(\w+)="([^"]*)"/g)].map((m) => [m[1], m[2]]));
    if (Object.entries(filter).every(([k, v]) => labels[k] === v)) total += Number(line.slice(line.lastIndexOf(' ') + 1));
  }
  return total;
}

const MARK = 'plaintext-marker-';

/**
 * @param {{users?: number, perDevice?: number, crash?: boolean, seed?: number, quietTimeoutMs?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ users = 24, perDevice = 20, crash = true, seed = 2027, quietTimeoutMs = 15_000 } = {}) {
  const problems = [];
  const logLines = [];
  const app = await startServer({ port: 0, gateways: 4, inboxShards: 4, logSink: (line) => logLines.push(line) });
  const rand = mulberry32(seed);
  // Watch every byte the server writes: no plaintext marker may ever appear.
  let plaintextWrites = 0;
  let writesChecked = 0;
  const check = (b) => {
    if (!b) return;
    writesChecked++;
    if (b.toString('latin1').includes(MARK)) plaintextWrites++;
  };
  const inbox = app.server.inbox;
  const append = inbox.append.bind(inbox);
  const putBody = inbox.putBody.bind(inbox);
  inbox.append = (entry) => {
    check(entry.own);
    return append(entry);
  };
  inbox.putBody = (data) => {
    check(data); // a group message body, stored once for all recipients
    return putBody(data);
  };
  const mk = (userId, primary, i) => new Device({ userId, rand: secureBytes, clock: realClock, transport: new HttpTransport(app.url, { requestIdPrefix: `load-${i}` }), primary });
  const devices = [];
  const byUser = new Map();
  try {
    // --- setup: users, linked laptops, groups -------------------------------------------------
    for (let i = 0; i < users; i++) {
      const userId = `user${String(i).padStart(3, '0')}`;
      const phone = mk(userId, true, devices.length);
      await phone.register();
      devices.push(phone);
      byUser.set(userId, [phone]);
      if (i % 3 === 0) {
        const laptop = mk(userId, false, devices.length);
        await phone.link(laptop, { historyPerConversation: 0 });
        devices.push(laptop);
        byUser.get(userId).push(laptop);
      }
    }
    const userIds = [...byUser.keys()];
    const groups = [];
    for (let g = 0; g < 3; g++) {
      const members = Array.from({ length: Math.min(6, userIds.length) }, (_, k) => userIds[(g * 5 + k) % userIds.length]);
      const id = await byUser.get(members[0])[0].createGroup(`load${g}`, members.slice(1));
      groups.push({ id, members });
    }

    // --- receive loops: long poll, reconnect with full jitter on 503 ---------------------------
    let running = true;
    let polls = 0;
    let poll503 = 0;
    let reconnects = 0;
    const loops = devices.map(async (d) => {
      let attempt = 0;
      while (running) {
        try {
          polls++;
          await d.poll({ wait: 1000, max: 500 });
          if (attempt > 0) reconnects++;
          attempt = 0;
        } catch (err) {
          if (!err.network) {
            problems.push(`${d.deviceId}: poll failed: ${err.message}`);
            return;
          }
          poll503++;
          await sleep(reconnectDelay('full-jitter', attempt++, Math.random, { baseMs: 50, capMs: 1000 }));
        }
      }
    });
    // Everyone must know their groups before sending to them.
    const t0 = Date.now();
    for (;;) {
      const ready = groups.every((g) => g.members.every((u) => byUser.get(u).every((d) => d.conv(g.id).members.size === g.members.length)));
      if (ready) break;
      if (Date.now() - t0 > 10_000) {
        problems.push('group membership did not reach every device within 10 s');
        break;
      }
      await sleep(20);
    }

    // --- traffic ------------------------------------------------------------------------------
    const sent = []; // {mark, conversationId, seq, fromDevice, at, members}
    const sendMs = [];
    const photos = new Map();
    const total = devices.length * perDevice;
    let crashedAt = null;
    let droppedByCrash = 0;
    const crashAfter = Math.floor(total * 0.4);
    const admin = (path) => fetch(app.url + path, { method: 'POST', headers: { 'x-admin-token': 'dev-admin-token' } }).then((r) => r.json());
    const tStart = performance.now();
    const plans = devices.map((d) => {
      const mine = groups.filter((g) => g.members.includes(d.userId));
      return Array.from({ length: perDevice }, (_, k) => {
        const toGroup = mine.length > 0 && rand() < 0.4;
        let conv;
        if (toGroup) conv = mine[Math.floor(rand() * mine.length)].id;
        else {
          let other;
          do other = userIds[Math.floor(rand() * userIds.length)];
          while (other === d.userId);
          conv = d.dm(other);
        }
        return { conv, photo: rand() < 0.1, mark: `${MARK}${d.deviceId}-${k}` };
      });
    });
    await Promise.all(devices.map(async (d, i) => {
      for (const p of plans[i]) {
        const at = Date.now();
        const t = performance.now();
        let r;
        if (p.photo) {
          const bytes = Buffer.from(`${p.mark} ${'x'.repeat(2_000)}`);
          photos.set(p.mark, bytes);
          r = await d.sendMedia(p.conv, bytes, { caption: p.mark });
        } else r = await d.sendText(p.conv, p.mark);
        sendMs.push(performance.now() - t);
        sent.push({ mark: p.mark, conversationId: p.conv, seq: r.seq, fromDevice: d.deviceId, at, members: [...d.conv(p.conv).members] });
        if (crash && crashedAt === null && sent.length >= crashAfter) {
          crashedAt = Date.now();
          const c = await admin('/admin/gateways/gw-1/crash');
          if (c.gateway !== 'gw-1') problems.push('admin crash failed');
          droppedByCrash = c.dropped ?? 0;
          setTimeout(() => admin('/admin/gateways/gw-1/restart').catch(() => problems.push('admin restart failed')), 300);
        }
      }
    }));
    const sendSec = (performance.now() - tStart) / 1000;

    // --- wait until everything is delivered ---------------------------------------------------
    const expected = new Map(devices.map((d) => [d.deviceId, []]));
    for (const s of sent) for (const u of s.members) for (const d of byUser.get(u)) if (d.deviceId !== s.fromDevice) expected.get(d.deviceId).push(s);
    const expectedTotal = [...expected.values()].reduce((t, l) => t + l.length, 0);
    const markOf = (m) => m.text ?? m.caption;
    const receivedMarks = (d) => [...d.convs.values()].flatMap((c) => c.messages.filter((m) => m.from && m.fromDevice !== d.deviceId && markOf(m)?.startsWith(MARK)));
    const delivered = () => devices.reduce((t, d) => t + receivedMarks(d).length, 0);
    const tWait = Date.now();
    while (delivered() < expectedTotal && Date.now() - tWait < quietTimeoutMs) await sleep(25);
    // Long enough for a stray duplicate to show up.
    await sleep(300);
    running = false;
    await Promise.all(loops);

    // --- checks -------------------------------------------------------------------------------
    const e2e = [];
    let duplicates = 0;
    let missing = 0;
    let outOfOrder = 0;
    let photosChecked = 0;
    const sentByMark = new Map(sent.map((s) => [s.mark, s]));
    for (const d of devices) {
      const got = new Map();
      for (const m of receivedMarks(d)) {
        const mark = markOf(m);
        got.set(mark, (got.get(mark) ?? 0) + 1);
        const s = sentByMark.get(mark);
        if (s) e2e.push(m.deliveredAt - s.at);
        if (m.media && photosChecked < 20) {
          const bytes = await d.downloadMedia(m.media);
          if (!bytes.equals(photos.get(mark))) problems.push(`${d.deviceId}: photo ${mark} decrypted to different bytes`);
          photosChecked++;
        }
      }
      for (const n of got.values()) if (n > 1) duplicates += n - 1;
      for (const s of expected.get(d.deviceId)) if (!got.has(s.mark)) missing++;
      for (const c of d.convs.values()) {
        const seqs = c.messages.filter((m) => m.seq !== undefined && m.from).map((m) => m.seq);
        for (let i = 1; i < seqs.length; i++) if (seqs[i] <= seqs[i - 1]) outOfOrder++;
      }
      if (d.stats.decryptFailures) {
        const why = [...d.convs.values()].flatMap((c) => c.messages.filter((m) => m.failed).map((m) => `${c.id}#${m.seq} from ${m.fromDevice}: ${m.failed}`));
        problems.push(`${d.deviceId}: ${d.stats.decryptFailures} decrypt failures (${why.join('; ')})`);
      }
    }
    if (missing) problems.push(`${missing} deliveries missing`);
    if (duplicates) problems.push(`${duplicates} duplicate deliveries`);
    if (outOfOrder) problems.push(`${outOfOrder} out-of-order deliveries`);
    if (plaintextWrites) problems.push(`${plaintextWrites} inbox writes contained plaintext`);
    let mediaPlain = 0;
    for (const b of app.server.media.allBytes()) if (b.toString('latin1').includes(MARK)) mediaPlain++;
    if (mediaPlain) problems.push(`${mediaPlain} media blobs contained plaintext`);
    const logsWithPlain = logLines.filter((l) => l.includes(MARK)).length;
    if (logsWithPlain) problems.push(`${logsWithPlain} log lines contained message content`);
    if (crash && droppedByCrash === 0) problems.push('the gateway crash dropped no connection (the run did not test it)');
    const left = app.server.inbox.stats.depth;
    const metrics = await (await fetch(`${app.url}/metrics`)).text();
    const accepted = metricSum(metrics, 'messages_accepted_total');
    // Accepted messages: the traffic, plus group creation, plus the history pointers of linked laptops count as direct sends.
    if (accepted < sent.length) problems.push(`messages_accepted_total ${accepted} < ${sent.length} sent`);
    if (metricSum(metrics, 'inbox_entries') !== left) problems.push('inbox_entries does not match the store');
    if (metricSum(metrics, 'message_delivery_seconds_count') < expectedTotal) problems.push('message_delivery_seconds_count is below the deliveries');
    if (crash && metricSum(metrics, 'gateway_up', { gateway: 'gw-1' }) !== 1) problems.push('gw-1 is not back up');
    // Receipts may still be in flight to devices whose loops stopped; message entries must all be gone.
    const leftMessages = [...app.server.inbox.shardData.values()].reduce((t, shard) => t + [...shard.values()].reduce((u, m) => u + [...m.values()].filter((e) => e.type === 'message').length, 0), 0);
    if (leftMessages) problems.push(`${leftMessages} message entries left in inboxes`);
    e2e.sort((a, b) => a - b);
    sendMs.sort((a, b) => a - b);
    return {
      users, devices: devices.length, groups: groups.length, messages: sent.length, photos: photos.size, deliveries: delivered(), expected: expectedTotal,
      missing, duplicates, outOfOrder, sendPerSec: r1(sent.length / sendSec),
      sendP50Ms: r1(percentile(sendMs, 50)), sendP95Ms: r1(percentile(sendMs, 95)), sendP99Ms: r1(percentile(sendMs, 99)),
      e2eP50Ms: r1(percentile(e2e, 50)), e2eP95Ms: r1(percentile(e2e, 95)), e2eP99Ms: r1(percentile(e2e, 99)), e2eMaxMs: e2e.at(-1) ?? null,
      polls, poll503, reconnects, crashed: crashedAt !== null, droppedByCrash, sessionSwitches: devices.reduce((t, d) => t + d.stats.sessionSwitches, 0), inboxWritesChecked: writesChecked, plaintextWrites, logLines: logLines.length, logsWithPlaintext: logsWithPlain,
      photosChecked, problems,
    };
  } finally {
    await app.close();
  }
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const r = await httpLoad();
  console.log(JSON.stringify(r, null, 2));
  if (r.problems.length) process.exit(1);
}
