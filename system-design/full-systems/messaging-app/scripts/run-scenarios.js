/**
 * Prints every worked example (the same code that writes the golden
 * files), for `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * Author: Animesh Kumar Dubey
 */

import { SCENARIOS } from './scenarios.js';

const n = (x) => (typeof x === 'number' ? x.toLocaleString('en-US') : String(x));
const list = (xs) => xs.map((x) => `"${x}"`).join(', ') || '(nothing)';
const sec = (x) => (x === null || x === undefined ? 'never (in 10 min)' : `${x} s`);

const sections = [
  ['1. End-to-end encryption: pre-keys, the ratchet, safety numbers', 'e2ee', (r) => [
    `Bob was offline; Alice used Bob's pre-key bundle (one-time pre-keys ${r.prekeys.oneTimeBefore} -> ${r.prekeys.oneTimeAfterFirstContact})`,
    `the server stores entries with fields [${r.serverView.entryFields.join(', ')}]; a body is {${r.serverView.bodyFields.join(', ')}}, the X3DH header {${r.serverView.x3dhHeaderFields.join(', ')}}`,
    `ciphertext sizes ${r.serverView.ciphertextBytes.join(', ')} bytes; plaintext found in server storage: ${r.serverView.plaintextFoundOnServer}`,
    `Bob got ${r.bobDelivered.map((m) => `#${m.seq} "${m.text}"`).join(', ')}`,
    `a thief copies Bob's session state: past message ${r.forwardSecrecy.pastMessage}; same chain before Bob replies ${r.forwardSecrecy.sameChainBeforeReply}; after one turn ${r.forwardSecrecy.afterOneTurn}; after two turns ${r.forwardSecrecy.afterTwoTurns}`,
    `safety number on both phones: ${r.safetyNumber.alice} (equal: ${r.safetyNumber.equal})`,
    `Bob reinstalls: ${r.safetyNumber.afterReinstall} (changed: ${r.safetyNumber.changed}); warnings ${r.safetyNumber.warnings.join(', ')}; send to the verified contact: ${r.safetyNumber.sendToVerifiedContactBlocked}`,
    `after Alice re-verifies: sent as #${r.safetyNumber.afterReVerify.seq}; the new phone got ${list(r.safetyNumber.newPhoneGot)}`,
    `malicious server adds ${r.ghostDevice.injected}: ${r.ghostDevice.result}`,
    `Carol uploaded ${r.prekeyExhaustion.uploaded} one-time pre-keys, ${r.prekeyExhaustion.bundlesRequested} bundles fetched: ${r.prekeyExhaustion.servedWithoutOneTimeKey} served without one; the first message still decrypts: ${list(r.prekeyExhaustion.firstMessageStillDecrypts)}`,
  ]],
  ['2. Multi-device: one copy per device, linking with history, unlinking', 'multidevice', (r) => [
    ...r.steps.map((s) => `${s.step.padEnd(48)} ${s.copies} copies, ${s.encryptions} encryptions, ${n(s.uploadBytes)} bytes up, ${s.attempts} attempt(s)`),
    `linked laptop imported ${r.historySync.imported} message(s) from an encrypted history blob: ${list(r.historySync.texts)}`,
    `each of Bob's devices got ${r.deliveredOnEachBobDevice.map(list).join(' | ')}; Alice got ${list(r.aliceGot)}; Bob's other devices got their own message ${r.bobsOtherDevicesGotTheirOwnMessage.map(list).join(' | ')}`,
    `Alice's warnings: ${r.aliceWarnings.join(', ')}; safety number unchanged by new devices: ${r.safetyNumberUnchangedByNewDevices}; tablet retired: ${r.tabletRetired}; 409 retries: ${r.retries409}`,
  ]],
  ['3. Groups: fan-out cost, removal and key rotation, media', 'groups', (r) => [
    ...r.fanout.map((f) => `${String(f.size).padStart(5)} members (${n(f.devices)} devices) ${f.mode.padEnd(11)} ` + f.messages.map((m) => `${m.message}: ${n(m.encryptions)} encryptions, ${n(m.uploadBytes)} B up`).join('; ')),
    `dave removed: sender key ${r.rotation.keyIdBefore} -> ${r.rotation.keyIdAfter}; dave with the new ciphertext: ${r.rotation.removedMemberWithCiphertext}; without rotation dave reads "${r.rotation.removedMemberWithoutRotation}"; dave received nothing: ${r.rotation.removedMemberReceivedNothing}`,
    `eve joins: got ${list(r.newMember.got)}, saw earlier messages: ${r.newMember.sawEarlierMessages}`,
    `photo ${n(r.media.photoBytes)} B: ${r.media.blobsUploaded} encrypted blob, ${n(r.media.uploadBytes)} B up (the blob once, plus the message that carries its key); members decrypted ${r.media.membersDecrypted.join(', ')}; plaintext on server ${r.media.plaintextOnServer}`,
  ]],
  ['4. Delivery: store-and-forward, receipts, order, timers, presence', 'delivery', (r) => [
    `bob offline: ${r.offline.inboxDepth} entries wait, ${r.offline.wakesSent} wake-up sent (${r.offline.wakesCoalesced} coalesced), payload ${JSON.stringify(r.offline.wakePayload)}`,
    `bob reconnects to ${r.offline.afterReconnect.gateway}: ${r.offline.afterReconnect.delivered.map(([s, t]) => `#${s} ${t}`).join(', ')}; inbox now ${r.offline.afterReconnect.inboxDepth}`,
    `lost ack: first poll ${list(r.lostAck.firstPoll)}; the inbox redelivers them, second poll delivers ${list(r.lostAck.secondPoll)} new (${r.lostAck.duplicatesDropped} duplicates dropped); inbox ${r.lostAck.inboxAfter}`,
    `lost send response: resent with the same client id -> seq ${r.lostResponse.seq}, deduped ${r.lostResponse.deduped} (server dedupes ${r.lostResponse.serverDeduped}); bob got ${list(r.lostResponse.bobGot)}`,
    `receipts: ${Object.entries(r.receipts).map(([k, v]) => `${k} ${v}`).join(', ')}`,
    `arrival order ${r.reorder.arrived.join(', ')} -> delivered ${r.reorder.deliveredAfterEach.map((d) => `[${d.join(',')}]`).join(' ')} (${r.reorder.duplicates} duplicate, held at most ${r.reorder.heldMax})`,
    `dave's clock is ${r.clocks.daveClockOffsetSec} s off: by server seq ${list(r.clocks.byServerSeq)}; by client clock ${list(r.clocks.byClientClock)}`,
    `disappearing (${r.disappearing.timerSec} s): on bob before ${r.disappearing.onBobBeforeTimer}, swept ${JSON.stringify(r.disappearing.sweptAfterTimer)}, on bob after ${r.disappearing.onBobAfterTimer}; offline laptop: ${r.disappearing.laptopCopiesExpiredOnServer} copy expired on the server, then got ${list(r.disappearing.laptopGot)} (held behind a gap: ${r.disappearing.laptopHeldBehindGap})`,
    `presence: ${Object.entries(r.presence).map(([k, v]) => `${k} ${v.visible ? `online ${v.online}` : 'hidden'}`).join(', ')}`,
  ]],
  ['5. Gateways: routing, fencing, the reconnect storm, rebalancing', 'gateways', (r) => [
    `${r.routing.devices} devices on ${r.routing.gateways} gateways: ${r.routing.connectionsMin} to ${r.routing.connectionsMax} each; ${r.routing.sample.device} -> ${r.routing.sample.gateway} epoch ${r.routing.sample.epoch}; delivered live: ${r.routing.routedLive}`,
    `late disconnect from a dead gateway, with epochs: still routable ${r.fencing.withEpochs.routableAfterLateDisconnect}; without: ${r.fencing.withoutEpochs.routableAfterLateDisconnect}`,
    ...r.storms.map((s) => `storm, refused work up to ${s.refusalDebtSec} s, ${s.policy.padEnd(11)} ${n(s.reconnected)}/${n(s.dropped)} back, ${n(s.rejectedHandshakes)} refused handshakes, peak ${n(s.peakAttemptsPer100ms)} per 100 ms, p50 ${sec(s.p50Sec)}, p99 ${sec(s.p99Sec)}`),
    `2 gateways added: max/mean ${r.rebalance.afterAdd.maxOverMean}; drain rounds: ${r.rebalance.afterDrain.rounds.map((x) => `#${x.round} ${x.maxOverMean}`).join(', ')}`,
    `inbox shards 8 -> 9 over ${n(r.shards.users)} users: ring moves ${r.shards.ringMoved}, modulo ${r.shards.moduloMoved}, ideal ${r.shards.idealMoved}; live move: ${r.shards.inboxMove.entriesMoved} of ${n(r.shards.inboxMove.entriesTotal)} entries, readable after ${n(r.shards.entriesReadableAfterMove)}`,
  ]],
  ['6. Capacity plan', 'capacity', (r) => r.at.map((x) => `${String(x.multiplier).padStart(3)}x (${n(x.dailyActiveUsers / 1e6)}M users): ${n(x.newYearPerSec)} msg/s at New Year, ${n(x.inboxWritesNewYearPerSec)} inbox writes/s, ${n(x.connectionsM)}M connections on ${n(x.gateways)} gateways, ${x.inboxStorageTB} TB inbox, ${x.mediaStoredPB} PB media, ${x.sequencerShards} sequencer / ${x.inboxShards} inbox shards`)],
];

for (const [title, name, show] of sections) {
  console.log(`\n${title}`);
  for (const line of show(await SCENARIOS[name]())) console.log(`  ${line}`);
}
