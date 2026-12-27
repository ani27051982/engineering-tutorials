/**
 * The worked examples. Each runs the real code (server, devices, crypto)
 * in one process on a virtual clock with seeded randomness, and returns
 * plain JSON, written to tests/regression/golden/<name>.json by
 * `make golden` and compared byte for byte by `make test`.
 *
 *   e2ee          pre-key bundles, X3DH, the ratchet, forward secrecy and
 *                 break-in recovery, the server's view, safety numbers,
 *                 a ghost device, one-time pre-keys running out
 *   multidevice   per-device fan-out, linking a device with history sync,
 *                 unlinking, what the contact sees
 *   groups        pairwise vs sender keys at 8 to 1,024 members, removal
 *                 and key rotation, a new member and old messages, media
 *   delivery      store-and-forward, push wake-ups, lost acks and lost
 *                 responses, receipts, reordering, client clocks vs server
 *                 seq, disappearing messages, presence privacy
 *   gateways      registry and routing, fencing, the reconnect storm,
 *                 rebalancing gateways and inbox shards
 *   capacity      the capacity plan
 *
 * Author: Animesh Kumar Dubey
 */

import { reconnectDelay } from '../src/backoff.js';
import { capacityPlan } from '../src/capacity.js';
import { mulberry32, seededBytes, SimClock } from '../src/clock.js';
import { DecryptError, unb64 } from '../src/crypto.js';
import { DeliveryBuffer } from '../src/delivery.js';
import { Device, TrustError } from '../src/device.js';
import { GatewayCluster } from '../src/gateway.js';
import { InboxStore } from '../src/inbox.js';
import { percentile } from '../src/metrics.js';
import { HashRing, ModuloPartitioner, movedFraction } from '../src/partitioning.js';
import { MessengerServer } from '../src/service.js';
import { LocalTransport } from '../src/transport.js';

const S = 1000;
const r2 = (x) => Math.round(x * 100) / 100;
const r3 = (x) => Math.round(x * 1000) / 1000;

/** A server and a device factory on one virtual clock. */
export function world({ seed = 'w', gateways = 4, inboxShards = 4, preKeys = 20, ...serverOptions } = {}) {
  const clock = new SimClock(1_767_225_600_000 - 3_600_000); // 2025-12-31 23:00 UTC
  const rand = seededBytes(seed);
  const server = new MessengerServer({ clock, rand, gateways, inboxShards, ...serverOptions });
  const mk = (userId, { primary = true, clockOffsetMs = 0, keys = preKeys, groupMode } = {}) => {
    const devClock = clockOffsetMs ? { now: () => clock.now() + clockOffsetMs } : clock;
    return new Device({ userId, rand, clock: devClock, transport: new LocalTransport(server), primary, preKeys: keys, groupMode });
  };
  const user = async (userId, o) => {
    const d = mk(userId, o);
    await d.register();
    return d;
  };
  return { clock, server, mk, user };
}

/** Does any byte the server stores contain one of these strings? */
export function plaintextOnServer(server, texts) {
  let found = 0;
  for (const b of server.storedBytes()) {
    const s = b.toString('latin1');
    for (const t of texts) if (s.includes(t)) found++;
  }
  return found;
}

/** What the server holds for a device right now, message entries only (receipts skipped). */
const messagesFor = (w, d) => w.server.fetch(d.deviceId).filter((e) => e.type === 'message');

const parseBody = (b64body) => JSON.parse(unb64(b64body).toString('utf8'));

// ---------------------------------------------------------------------------
// 1. e2ee
// ---------------------------------------------------------------------------

export async function e2eeScenario() {
  const w = world({ seed: 'e2ee' });
  const alice = await w.user('alice');
  const bob = await w.user('bob');
  const dm = alice.dm('bob');
  const opkBefore = w.server.directory.preKeyCount(bob.deviceId);
  const texts = ['Happy New Year, Bob!', 'Are you coming to the party?', 'Bring the sparklers'];
  // Bob is offline: Alice encrypts from Bob's pre-key bundle.
  for (const t of texts) await alice.sendText(dm, t);
  const raw = messagesFor(w, bob);
  const first = parseBody(raw[0].own);
  const serverView = {
    entryFields: Object.keys(raw[0]).sort(),
    bodyFields: Object.keys(first).sort(),
    x3dhHeaderFields: Object.keys(first.x).sort(),
    ciphertextBytes: raw.map((e) => unb64(e.own).length),
    plaintextFoundOnServer: plaintextOnServer(w.server, texts),
  };
  const opkAfter = w.server.directory.preKeyCount(bob.deviceId);
  const delivered = await bob.poll();
  const bobSession = bob.sessions.get(alice.deviceId);
  // A thief copies Bob's whole session state right now.
  const stolen = bobSession.steal();
  const tryWith = (s, entry) => {
    const b = parseBody(entry.own);
    try {
      return `read: ${JSON.parse(s.decrypt(b.h, b.c, dm).toString()).text}`;
    } catch (err) {
      return err instanceof DecryptError ? 'cannot decrypt' : `unexpected: ${err.message}`;
    }
  };
  const forward = { pastMessage: tryWith(stolen, raw[0]) };
  // Same sending chain (Alice has not heard back yet): the stolen chain key works.
  await alice.sendText(dm, 'One more thing before you reply');
  const [sameChain] = messagesFor(w, bob);
  forward.sameChainBeforeReply = tryWith(stolen.steal(), sameChain);
  await bob.poll();
  // Bob replies (new ratchet key), Alice answers in a fresh chain.
  await bob.sendText(dm, 'Yes! See you at 11');
  await alice.poll();
  await alice.sendText(dm, 'Great, the address is on the invite');
  const [afterTurn] = messagesFor(w, bob);
  // Bob's next ratchet key pair was already in the stolen state, so one turn is not enough.
  forward.afterOneTurn = tryWith(stolen.steal(), afterTurn);
  await bob.poll();
  // Bob answers again with a NEW ratchet key pair the thief never saw: healed.
  await bob.sendText(dm, 'Got it, thanks');
  await alice.poll();
  await alice.sendText(dm, 'Text me when you are outside');
  const [afterTwoTurns] = messagesFor(w, bob);
  forward.afterTwoTurns = tryWith(stolen.steal(), afterTwoTurns);
  await bob.poll();
  forward.dhStepsBob = bob.sessions.get(alice.deviceId).stats.dhSteps;
  forward.dhStepsAlice = alice.sessions.get(bob.deviceId).stats.dhSteps;

  // Safety numbers: equal on both phones.
  const numberAlice = alice.safetyNumberWith('bob');
  const numberBob = bob.safetyNumberWith('alice');
  // Bob reinstalls: a new account key.
  alice.markVerified('bob');
  const bob2 = await w.user('bob');
  let blocked = null;
  try {
    await alice.sendText(dm, 'Did you get my last message?');
  } catch (err) {
    blocked = err instanceof TrustError ? err.message : `unexpected: ${err.message}`;
  }
  const newNumber = alice.safetyNumberWith('bob');
  alice.markVerified('bob'); // they compared the new number in person
  const afterVerify = await alice.sendText(dm, 'Did you get my last message?');
  const bob2Got = (await bob2.poll()).map((m) => m.text);

  // A malicious server adds a ghost device to Bob's account.
  const ghost = 'bob.0badc0de';
  w.server.directory.devices.set(ghost, { deviceId: ghost, userId: 'bob', ik: 'AA==', sk: 'AA==', oneTimePreKeys: [], signedPreKey: {}, retired: false });
  w.server.directory.users.get('bob').active.add(ghost);
  let ghostResult = null;
  try {
    await alice.sendText(dm, 'This must not reach the ghost');
    ghostResult = 'sent (BAD)';
  } catch (err) {
    ghostResult = err instanceof TrustError ? err.message : `unexpected: ${err.message}`;
  }
  w.server.directory.users.get('bob').active.delete(ghost);

  // One-time pre-keys run out: bundles still work, without the extra DH.
  const carol = await w.user('carol', { keys: 3 });
  const servedBefore = w.server.directory.stats.prekeyFallback;
  for (let i = 0; i < 5; i++) await w.server.directory.bundles('carol');
  const fallback = w.server.directory.stats.prekeyFallback - servedBefore;
  const dave = await w.user('dave');
  await dave.sendText(dave.dm('carol'), 'hi carol');
  const carolGot = (await carol.poll()).map((m) => m.text);

  return {
    prekeys: { oneTimeBefore: opkBefore, oneTimeAfterFirstContact: opkAfter, bobWasOffline: true },
    serverView,
    bobDelivered: delivered.map((m) => ({ seq: m.seq, text: m.text })),
    forwardSecrecy: forward,
    safetyNumber: {
      alice: numberAlice, bob: numberBob, equal: numberAlice === numberBob,
      afterReinstall: newNumber, changed: newNumber !== numberAlice,
      warnings: alice.warnings.map((x) => x.kind), sendToVerifiedContactBlocked: blocked,
      afterReVerify: { seq: afterVerify.seq, attempts: afterVerify.attempts }, newPhoneGot: bob2Got,
    },
    ghostDevice: { injected: ghost, result: ghostResult },
    prekeyExhaustion: { uploaded: 3, bundlesRequested: 5, servedWithoutOneTimeKey: fallback, firstMessageStillDecrypts: carolGot },
  };
}

// ---------------------------------------------------------------------------
// 2. multidevice
// ---------------------------------------------------------------------------

export async function multideviceScenario() {
  const w = world({ seed: 'multi' });
  const alice = await w.user('alice');
  const bob = await w.user('bob');
  const bobLaptop = w.mk('bob', { primary: false });
  const bobTablet = w.mk('bob', { primary: false });
  const dm = alice.dm('bob');
  const steps = [];
  const step = async (label, device, text) => {
    const enc0 = device.stats.encryptions;
    const up0 = device.stats.uploadBytes;
    const r = await device.sendText(dm, text);
    steps.push({ step: label, from: device.deviceId, copies: r.recipients, encryptions: device.stats.encryptions - enc0, uploadBytes: device.stats.uploadBytes - up0, attempts: r.attempts });
  };
  await step('alice to bob (phone only)', alice, 'Countdown starts at 23:59');
  const numberBefore = alice.safetyNumberWith('bob');
  await bob.poll();
  await bob.link(bobLaptop);
  await bob.link(bobTablet);
  const laptopHistory = { imported: bobLaptop.historyImported ?? 0 };
  await bobLaptop.poll();
  await bobTablet.poll();
  laptopHistory.imported = bobLaptop.historyImported;
  laptopHistory.texts = bobLaptop.texts(dm);
  await step('alice to bob (phone, laptop, tablet)', alice, 'Ten seconds!');
  const allGot = await Promise.all([bob, bobLaptop, bobTablet].map(async (d) => (await d.poll()).map((m) => m.text)));
  await step('bob from laptop (alice + 2 more devices of bob)', bobLaptop, 'Happy New Year!!');
  const aliceGot = (await alice.poll()).map((m) => m.text);
  const syncGot = [(await bob.poll()).map((m) => m.text), (await bobTablet.poll()).map((m) => m.text)];
  await bob.unlink(bobTablet.deviceId);
  await step('alice to bob after the tablet is unlinked', alice, 'Did the tablet go?');
  const tabletAfter = w.server.directory.devices.get(bobTablet.deviceId).retired;
  return {
    steps,
    deviceIds: { bob: [bob.deviceId, bobLaptop.deviceId, bobTablet.deviceId] },
    historySync: { ...laptopHistory, viaEncryptedBlob: true },
    deliveredOnEachBobDevice: allGot,
    aliceGot,
    bobsOtherDevicesGotTheirOwnMessage: syncGot,
    aliceWarnings: alice.warnings.map((x) => `${x.kind} ${x.deviceId ?? ''}`.trim()),
    safetyNumberUnchangedByNewDevices: numberBefore === alice.safetyNumberWith('bob'),
    tabletRetired: tabletAfter,
    retries409: alice.stats.retries409,
  };
}

// ---------------------------------------------------------------------------
// 3. groups
// ---------------------------------------------------------------------------

async function fanoutCost(size, mode) {
  const w = world({ seed: `fan-${size}`, preKeys: 2 });
  const rand = mulberry32(size);
  const users = [];
  for (let i = 0; i < size; i++) {
    const u = await w.user(`m${i}`, { keys: 2, groupMode: mode });
    users.push(u);
    if (rand() < 0.4) await u.link(w.mk(`m${i}`, { primary: false, keys: 2 }), { historyPerConversation: 0 }); // 1.4 devices per member
  }
  const sender = users[0];
  const g = await sender.createGroup(`fam${size}`, users.slice(1).map((u) => u.userId));
  const out = [];
  for (const label of ['first message', 'second message']) {
    const e0 = sender.stats.encryptions;
    const u0 = sender.stats.uploadBytes;
    const s0 = w.server.inbox.stats.bytesWritten;
    const r = await sender.sendText(g, `${label} to ${size}`);
    out.push({ message: label, recipientDevices: r.recipients, encryptions: sender.stats.encryptions - e0, uploadBytes: sender.stats.uploadBytes - u0, serverStoredBytes: w.server.inbox.stats.bytesWritten - s0 });
  }
  const devices = [...w.server.directory.users.values()].reduce((t, u) => t + u.active.size, 0);
  return { size, devices, mode, messages: out };
}

export async function groupsScenario() {
  const fanout = [];
  for (const size of [8, 64, 256, 1024]) for (const mode of ['pairwise', 'sender-keys']) fanout.push(await fanoutCost(size, mode));

  // Removal and rotation.
  const w = world({ seed: 'groups' });
  const [alice, bob, carol, dave] = [await w.user('alice'), await w.user('bob'), await w.user('carol'), await w.user('dave')];
  const g = await alice.createGroup('party', ['bob', 'carol', 'dave']);
  for (const d of [bob, carol, dave]) await d.poll();
  await alice.sendText(g, 'Party at 22:00');
  for (const d of [bob, carol, dave]) await d.poll();
  const keyBefore = alice.ownSenderKeys.get(g).keyId;
  const oldKey = alice.ownSenderKeys.get(g);
  await alice.changeMembers('party', { remove: ['dave'] });
  for (const d of [bob, carol, dave]) await d.poll();
  const r = await alice.sendText(g, 'Plan B: the roof terrace');
  const keyAfter = alice.ownSenderKeys.get(g).keyId;
  const [entry] = messagesFor(w, bob);
  // Dave got hold of the ciphertext anyway (a leaked backup, a compromised server):
  const daveKey = dave.peerSenderKeys.get(`${g}|${alice.deviceId}`)?.get(keyBefore);
  const msg = JSON.parse(unb64(entry.shared).toString());
  let daveRead;
  try {
    daveRead = daveKey ? daveKey.decrypt(msg).toString() : 'no key';
  } catch (err) {
    daveRead = err instanceof DecryptError ? 'cannot decrypt' : err.message;
  }
  // Without rotation (the bug): Alice keeps encrypting with the old key.
  const leaked = oldKey.encrypt(Buffer.from(JSON.stringify({ k: 'text', text: 'Plan B: the roof terrace' })));
  let daveReadWithoutRotation;
  try {
    daveReadWithoutRotation = JSON.parse(daveKey.decrypt(leaked).toString()).text;
  } catch (err) {
    daveReadWithoutRotation = err.message;
  }
  const membersGot = [await bob.poll(), await carol.poll()].map((x) => x.map((m) => m.text));
  const daveGotNothing = (await dave.poll()).length === 0;
  // A new member cannot read what was sent before they joined.
  const eve = await w.user('eve');
  await alice.changeMembers('party', { add: ['eve'] });
  await eve.poll();
  await alice.sendText(g, 'Welcome Eve');
  const eveGot = (await eve.poll()).map((m) => m.text);
  const eveHistory = eve.texts(g);

  // Media to the group: the photo is uploaded once, only the key fans out.
  const photo = Buffer.alloc(200_000, 0x5a);
  const u0 = alice.stats.uploadBytes;
  const blobs0 = w.server.media.stats.uploaded;
  await alice.sendMedia(g, photo, { caption: 'fireworks' });
  const mediaUpload = alice.stats.uploadBytes - u0;
  const got = await Promise.all([bob, carol, eve].map(async (d) => {
    const m = (await d.poll()).find((x) => x.media);
    return (await d.downloadMedia(m.media)).equals(photo);
  }));
  return {
    fanout,
    rotation: {
      removed: 'dave', keyIdBefore: keyBefore, keyIdAfter: keyAfter, rotated: keyBefore !== keyAfter, seq: r.seq,
      removedMemberWithCiphertext: daveRead, removedMemberWithoutRotation: daveReadWithoutRotation, removedMemberReceivedNothing: daveGotNothing,
      remainingMembersGot: membersGot,
    },
    newMember: { got: eveGot, sawEarlierMessages: eveHistory.includes('Party at 22:00') },
    media: { photoBytes: photo.length, blobsUploaded: w.server.media.stats.uploaded - blobs0, uploadBytes: mediaUpload, membersDecrypted: got, plaintextOnServer: plaintextOnServer(w.server, ['fireworks', 'Plan B', 'Party at']) },
  };
}

// ---------------------------------------------------------------------------
// 4. delivery
// ---------------------------------------------------------------------------

export async function deliveryScenario() {
  const w = world({ seed: 'delivery' });
  const alice = await w.user('alice');
  const bob = await w.user('bob');
  const dm = alice.dm('bob');
  // Bob is offline: everything waits in Bob's inbox; one content-free wake-up.
  for (let i = 1; i <= 5; i++) await alice.sendText(dm, `msg ${i}`);
  const offline = { inboxDepth: w.server.inbox.depthOf('bob', bob.deviceId), wakesSent: w.server.push.stats.sent, wakesCoalesced: w.server.push.stats.coalesced, wakePayload: w.server.push.sent.at(-1)?.payload ?? null };
  const conn = w.server.connect(bob.deviceId);
  const got = (await bob.poll()).map((m) => [m.seq, m.text]);
  offline.afterReconnect = { delivered: got, inboxDepth: w.server.inbox.depthOf('bob', bob.deviceId), gateway: conn.gatewayId };
  w.clock.run(w.clock.now() + 1_000);

  // Lost ack: the inbox sends the entries again; the device drops the duplicates.
  bob.transport.faults.loseAckRequests = 1;
  await alice.sendText(dm, 'msg 6');
  await alice.sendText(dm, 'msg 7');
  const firstPoll = (await bob.poll()).map((m) => m.text);
  const secondPoll = (await bob.poll()).map((m) => m.text);
  const lostAck = { firstPoll, secondPoll, duplicatesDropped: bob.stats.duplicatesDropped, inboxAfter: w.server.inbox.depthOf('bob', bob.deviceId) };

  // Lost response: Alice resends the same envelope; stored once.
  alice.transport.faults.loseSendResponses = 1;
  const resent = await alice.sendText(dm, 'msg 8');
  const lostResponse = { seq: resent.seq, deduped: resent.deduped, serverDeduped: w.server.stats.deduped, bobGot: (await bob.poll()).map((m) => m.text) };

  // Receipts: sent -> delivered -> read.
  const st = await alice.sendText(dm, 'Are you there?');
  const receipts = { afterSend: alice.status(dm, st.seq) };
  await bob.poll();
  await alice.poll();
  receipts.afterBobFetched = alice.status(dm, st.seq);
  await bob.markRead(dm);
  await alice.poll();
  receipts.afterBobRead = alice.status(dm, st.seq);
  const carol = await w.user('carol');
  const g = await alice.createGroup('trio', ['bob', 'carol']);
  await bob.poll();
  await carol.poll();
  const gs = await alice.sendText(g, 'Group: who brings ice?');
  await bob.poll();
  await carol.poll();
  await bob.markRead(g);
  await alice.poll();
  receipts.groupAfterOneOfTwoRead = alice.status(g, gs.seq);
  await carol.markRead(g);
  await alice.poll();
  receipts.groupAfterBothRead = alice.status(g, gs.seq);
  bob.readReceipts = false;
  const off = await alice.sendText(dm, 'read receipts off?');
  await bob.poll();
  await bob.markRead(dm);
  await alice.poll();
  receipts.readReceiptsOff = alice.status(dm, off.seq);

  // Reordering: entries arrive 3, 1, 2; delivered 1, 2, 3.
  const buf = new DeliveryBuffer();
  const order = [];
  for (const e of [{ seq: 3, prev: 2 }, { seq: 1, prev: 0 }, { seq: 1, prev: 0 }, { seq: 2, prev: 1 }]) order.push(buf.offer(e).map((x) => x.seq));
  const reorder = { arrived: [3, 1, 1, 2], deliveredAfterEach: order, duplicates: buf.stats.duplicates, heldMax: buf.stats.heldMax };

  // Client clocks vs server sequence numbers: Dave's phone is 3 minutes slow.
  const dave = await w.user('dave', { clockOffsetMs: -180_000 });
  const erin = await w.user('erin');
  const g2 = await erin.createGroup('newyear', ['dave', 'alice']);
  await dave.poll();
  await alice.poll();
  w.clock.run(w.clock.now() + 2_000);
  await erin.sendText(g2, 'Who has the champagne?');
  w.clock.run(w.clock.now() + 5_000);
  await dave.poll();
  await dave.sendText(g2, 'I do!');
  await alice.poll();
  const msgs = alice.convs.get(g2).messages.filter((m) => m.text);
  const clocks = {
    byServerSeq: [...msgs].sort((a, b) => a.seq - b.seq).map((m) => m.text),
    byClientClock: [...msgs].sort((a, b) => a.sentAt - b.sentAt).map((m) => m.text),
    daveClockOffsetSec: -180,
  };

  // Disappearing messages: a 60 s timer; Bob's laptop is offline for longer.
  const bobLaptop = w.mk('bob', { primary: false });
  await bob.link(bobLaptop);
  await bobLaptop.poll();
  await alice.setTimer(dm, 60);
  await bob.poll();
  await bobLaptop.poll();
  await alice.sendText(dm, 'This will vanish in a minute');
  await bob.poll();
  const beforeTimer = bob.texts(dm).includes('This will vanish in a minute');
  w.clock.run(w.clock.now() + 61_000);
  w.server.expire();
  const swept = { bob: bob.sweep(), alice: alice.sweep() };
  await alice.sendText(dm, 'And this one too');
  const laptopGot = await bobLaptop.poll();
  const disappearing = {
    timerSec: 60, onBobBeforeTimer: beforeTimer, sweptAfterTimer: swept, onBobAfterTimer: bob.texts(dm).includes('This will vanish in a minute'),
    laptopCopiesExpiredOnServer: w.server.inbox.stats.expired, laptopGot: laptopGot.map((m) => m.text),
    laptopHeldBehindGap: bobLaptop.convs.get(dm).buffer.held,
  };

  // Presence and its privacy settings.
  w.server.presence.setVisibility('bob', 'contacts');
  const presence = { bobContactsOnly: w.server.presence.view('alice', 'bob') };
  w.server.directory.setContacts('bob', ['alice']);
  presence.afterBobAddsAlice = w.server.presence.view('alice', 'bob');
  w.server.presence.setVisibility('alice', 'nobody');
  presence.aliceHidesLastSeen = w.server.presence.view('alice', 'bob');

  return { offline, lostAck, lostResponse, receipts, reorder, clocks, disappearing, presence };
}

// ---------------------------------------------------------------------------
// 5. gateways
// ---------------------------------------------------------------------------

/** Reconnect storm on the real GatewayCluster: one gateway of four dies. */
function storm(policy, refusalDebtSec, { devices = 8_000, gateways = 4, acceptPerSec = 50, horizonMs = 600_000 } = {}) {
  const clock = new SimClock(0);
  const rand = mulberry32(42);
  const c = new GatewayCluster({ count: gateways, clock, leaseMs: 5_000, refusalDebtSec });
  const ids = Array.from({ length: devices }, (_, i) => `d${i}.${i.toString(16).padStart(8, '0')}`);
  for (const id of ids) c.connect(id, {});
  for (const g of c.gateways.values()) Object.assign(g, { acceptPerSec, tokens: acceptPerSec, refilledAt: 0 });
  const attemptsPer100ms = new Map();
  const reconnectedAt = [];
  let rejected = 0;
  const attempt = (id, n, droppedAt) => {
    const slot = Math.floor(clock.now() / 100);
    attemptsPer100ms.set(slot, (attemptsPer100ms.get(slot) ?? 0) + 1);
    const r = c.connect(id, {});
    if (r.ok) reconnectedAt.push(clock.now() - droppedAt);
    else {
      rejected++;
      clock.after(reconnectDelay(policy, n + 1, rand), () => attempt(id, n + 1, droppedAt));
    }
  };
  const drop = (id) => {
    const at = clock.now();
    clock.after(reconnectDelay(policy, 0, rand), () => attempt(id, 0, at));
  };
  let droppedCount = 0;
  clock.after(1_000, () => {
    const dropped = c.crash('gw-0');
    droppedCount = dropped.length;
    for (const x of dropped) drop(x.deviceId);
  });
  clock.run(horizonMs);
  reconnectedAt.sort((a, b) => a - b);
  const all = reconnectedAt.length === droppedCount;
  const pct = (p) => (reconnectedAt.length * 100 >= p * droppedCount ? r2(percentile(reconnectedAt, (p * droppedCount) / reconnectedAt.length) / S) : null);
  return {
    policy, refusalDebtSec, dropped: droppedCount, reconnected: reconnectedAt.length, rejectedHandshakes: rejected,
    peakAttemptsPer100ms: Math.max(...attemptsPer100ms.values()),
    p50Sec: pct(50), p99Sec: pct(99), allBackSec: all ? r2(reconnectedAt.at(-1) / S) : null,
  };
}

export async function gatewaysScenario() {
  // Registry and routing.
  const w = world({ seed: 'gw', gateways: 8 });
  const alice = await w.user('alice');
  const devices = [];
  for (let i = 0; i < 400; i++) devices.push(await w.user(`u${i}`, { keys: 1 }));
  for (const d of devices) w.server.connect(d.deviceId);
  const load = Object.values(w.server.gateways.load());
  const target = devices[7];
  const reg = w.server.gateways.registry.lookup(target.deviceId);
  const live0 = w.server.stats.pushedLive;
  await alice.sendText(alice.dm(target.userId), 'routed');
  const routing = {
    devices: devices.length, gateways: 8, connectionsMin: Math.min(...load), connectionsMax: Math.max(...load),
    sample: { device: target.deviceId, gateway: reg.gatewayId, epoch: reg.epoch }, routedLive: w.server.stats.pushedLive - live0,
  };

  // Fencing: a late disconnect from the crashed gateway must not unregister the new connection.
  const fence = (fenced) => {
    const clock = new SimClock(0);
    const c = new GatewayCluster({ count: 3, clock, leaseMs: 60_000 });
    const first = c.connect('x.00000001', {});
    c.crash(first.gatewayId);
    const second = c.connect('x.00000001', {});
    if (fenced) c.registry.unregister('x.00000001', first.gatewayId, first.epoch);
    else c.registry.unregisterUnfenced('x.00000001');
    return { first: `${first.gatewayId}#${first.epoch}`, second: `${second.gatewayId}#${second.epoch}`, routableAfterLateDisconnect: c.route('x.00000001') !== null };
  };
  const fencing = { withEpochs: fence(true), withoutEpochs: fence(false) };

  // Reconnect storm: one gateway of four dies (2,000 devices), 50 handshakes/s per survivor.
  const storms = [0.5, 1].flatMap((debt) => ['fixed', 'exponential', 'full-jitter'].map((p) => storm(p, debt)));

  // Rebalancing gateways: 8 -> 10. New gateways get only new connections until old ones drain.
  const clock = new SimClock(0);
  const c = new GatewayCluster({ count: 8, clock });
  const rand = mulberry32(7);
  for (let i = 0; i < 8_000; i++) c.connect(`r${i}.${i.toString(16).padStart(8, '0')}`, {});
  c.addGateway();
  c.addGateway();
  const spread = () => {
    const v = Object.values(c.load());
    return r2(Math.max(...v) / (v.reduce((a, b) => a + b, 0) / v.length));
  };
  const afterAdd = { load: c.load(), maxOverMean: spread() };
  // Drain in small rounds (10% of each old gateway, reconnecting with 30 s of jitter) until balanced.
  const rounds = [];
  for (let round = 1; round <= 6 && spread() > 1.05; round++) {
    let moved = 0;
    for (let i = 0; i < 8; i++) {
      for (const x of c.drain(`gw-${i}`, 0.1)) {
        moved++;
        clock.after(Math.floor(rand() * 30_000), () => c.connect(x.deviceId, {}));
      }
    }
    clock.run(clock.now() + 60_000);
    const v = c.load();
    rounds.push({ round, drained: moved, oldGatewayAvg: Math.round(Object.values(v).slice(0, 8).reduce((a, b) => a + b, 0) / 8), newGateways: [v['gw-8'], v['gw-9']], maxOverMean: spread() });
  }
  const afterDrain = { load: c.load(), maxOverMean: spread(), rounds };

  // Inbox shards: 8 -> 9.
  const users = Array.from({ length: 100_000 }, (_, i) => `user${i}`);
  const ring8 = new HashRing(Array.from({ length: 8 }, (_, i) => `inbox-${i}`));
  const mod8 = new ModuloPartitioner(ring8.shards);
  const inbox = new InboxStore({ shards: 8 });
  for (let i = 0; i < 2_000; i++) inbox.append({ userId: `user${i}`, deviceId: `user${i}.00000001`, type: 'message', conversationId: 'c', seq: 1, prev: 0, own: Buffer.alloc(10), serverTs: 0 });
  const move = inbox.addShard();
  let readable = 0;
  for (let i = 0; i < 2_000; i++) readable += inbox.fetch(`user${i}`, `user${i}.00000001`).length;
  const shards = {
    users: users.length, ringMoved: r3(movedFraction(ring8, ring8.with('inbox-8'), users)), moduloMoved: r3(movedFraction(mod8, mod8.with('inbox-8'), users)),
    idealMoved: r3(1 / 9), inboxMove: move, entriesReadableAfterMove: readable,
  };
  return { routing, fencing, storms, rebalance: { afterAdd, afterDrain }, shards };
}

// ---------------------------------------------------------------------------
// 6. capacity
// ---------------------------------------------------------------------------

export async function capacityScenario() {
  return capacityPlan();
}

export const SCENARIOS = {
  e2ee: e2eeScenario,
  multidevice: multideviceScenario,
  groups: groupsScenario,
  delivery: deliveryScenario,
  gateways: gatewaysScenario,
  capacity: capacityScenario,
};
