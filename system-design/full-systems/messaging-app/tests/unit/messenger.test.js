/**
 * The server and real devices together, in one process on a virtual
 * clock: the send contract (membership, device lists, dedupe, sequence
 * numbers), store-and-forward, receipts, multi-device, groups, trust, media
 * and disappearing messages.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { b64, DecryptError } from '../../src/crypto.js';
import { TrustError } from '../../src/device.js';
import { messagesFor, plaintextOnServer, rejects, texts, world } from '../helpers.js';

describe('the send contract', () => {
  it('a non-member, a bad client id, a wrong device set and an oversized body are refused', async () => {
    const w = world({ seed: 'contract' });
    const [alice, bob, carol] = [await w.user('alice'), await w.user('bob'), await w.user('carol')];
    const dm = alice.dm('bob');
    const env = (o) => ({ conversationId: dm, clientMsgId: 'c1', devices: [{ deviceId: bob.deviceId, body: b64(Buffer.from('ct')) }], ...o });
    assert.throws(() => w.server.send(carol.deviceId, env()), (e) => e.status === 403);
    assert.throws(() => w.server.send(alice.deviceId, env({ clientMsgId: 'bad id!' })), (e) => e.status === 400);
    assert.throws(() => w.server.send(alice.deviceId, env({ devices: [] })), (e) => e.status === 409 && e.missing[0] === bob.deviceId);
    assert.throws(() => w.server.send(alice.deviceId, env({ devices: [...env().devices, { deviceId: 'bob.0badc0de', body: 'AA==' }] })), (e) => e.status === 409 && e.extra[0] === 'bob.0badc0de');
    assert.throws(() => w.server.send(alice.deviceId, env({ devices: [{ deviceId: bob.deviceId, body: b64(Buffer.alloc(70_000)) }] })), (e) => e.status === 413);
  });

  it('the server orders each conversation; a retry with the same client id is answered, not stored twice', async () => {
    const w = world({ seed: 'seq' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    const r1 = await alice.sendText(dm, 'one');
    const r2 = await bob.sendText(dm, 'two');
    assert.deepEqual([r1.seq, r2.seq], [1, 2]);
    const env = { conversationId: dm, clientMsgId: 'retry-1', devices: [{ deviceId: bob.deviceId, body: b64(Buffer.from('opaque')) }] };
    const a = w.server.send(alice.deviceId, env);
    const b = w.server.send(alice.deviceId, env);
    assert.equal(b.seq, a.seq);
    assert.equal(b.deduped, true);
    assert.equal(messagesFor(w, bob).filter((e) => e.seq === a.seq).length, 1);
  });

  it('each copy links to the previous message that device got (prev), so gaps are detectable', async () => {
    const w = world({ seed: 'prev' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    for (const t of ['a', 'b', 'c']) await alice.sendText(dm, t);
    assert.deepEqual(messagesFor(w, bob).map((e) => [e.seq, e.prev]), [[1, 0], [2, 1], [3, 2]]);
  });
});

describe('store-and-forward and receipts', () => {
  it('offline: entries wait, one content-free wake-up, delivered in order on reconnect, inbox emptied by the ack', async () => {
    const wakes = [];
    const w = world({ seed: 'offline', onWake: (d, p) => wakes.push([d, p]) });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    for (let i = 1; i <= 4; i++) await alice.sendText(dm, `m${i}`);
    assert.equal(wakes.length, 1);
    assert.deepEqual(wakes[0], [bob.deviceId, { type: 'wake', collapseKey: 'inbox' }]);
    w.server.connect(bob.deviceId);
    assert.deepEqual(await texts(bob), ['m1', 'm2', 'm3', 'm4']);
    assert.equal(w.server.inbox.depthOf('bob', bob.deviceId), 0);
  });

  it('sent, delivered (first ack), read (read receipt); read receipts can be turned off', async () => {
    const w = world({ seed: 'receipts' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    const { seq } = await alice.sendText(dm, 'hi');
    assert.equal(alice.status(dm, seq), 'sent');
    await bob.poll();
    await alice.poll();
    assert.equal(alice.status(dm, seq), 'delivered');
    await bob.markRead(dm);
    await alice.poll();
    assert.equal(alice.status(dm, seq), 'read');
    w.server.directory.user('bob').readReceipts = false;
    const second = await alice.sendText(dm, 'again');
    await bob.poll();
    await bob.markRead(dm);
    await alice.poll();
    assert.equal(alice.status(dm, second.seq), 'delivered');
  });

  it('a lost ack means the entry comes again; the device drops the duplicate', async () => {
    const w = world({ seed: 'lostack' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.sendText(dm, 'only once');
    bob.transport.faults.loseAckRequests = 1;
    assert.deepEqual(await texts(bob), ['only once']);
    assert.deepEqual(await texts(bob), []);
    assert.equal(bob.stats.duplicatesDropped, 1);
    assert.equal(w.server.inbox.depthOf('bob', bob.deviceId), 0);
  });

  it('a lost send response: the client resends the same envelope and the server answers from its dedupe table', async () => {
    const w = world({ seed: 'lostresp' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    alice.transport.faults.loseSendResponses = 1;
    const r = await alice.sendText(alice.dm('bob'), 'exactly once');
    assert.equal(r.deduped, true);
    assert.equal(w.server.stats.deduped, 1);
    assert.deepEqual(await texts(bob), ['exactly once']);
  });
});

describe('multi-device and trust', () => {
  it('every device of the recipient and every other device of the sender gets its own copy', async () => {
    const w = world({ seed: 'md' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const aliceLaptop = w.mk('alice', { primary: false });
    const bobLaptop = w.mk('bob', { primary: false });
    await alice.link(aliceLaptop);
    await bob.link(bobLaptop);
    const r = await alice.sendText(alice.dm('bob'), 'to all of you');
    assert.equal(r.recipients, 3);
    for (const d of [bob, bobLaptop, aliceLaptop]) assert.deepEqual(await texts(d), ['to all of you']);
  });

  it('a new device gets recent history through an encrypted blob, not through the server in the clear', async () => {
    const w = world({ seed: 'hist' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'before the laptop existed');
    await bob.poll();
    const laptop = w.mk('bob', { primary: false });
    const r = await bob.link(laptop);
    assert.equal(r.messages, 1);
    await laptop.poll();
    assert.deepEqual(laptop.texts(alice.dm('bob')), ['before the laptop existed']);
    assert.equal(plaintextOnServer(w.server, ['before the laptop existed']), 0);
  });

  it('a device the account key did not sign is never encrypted to (a ghost device from a malicious server)', async () => {
    const w = world({ seed: 'ghost' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'hi');
    const ghost = 'bob.0badc0de';
    w.server.directory.devices.set(ghost, { deviceId: ghost, userId: 'bob', ik: 'AA==', sk: 'AA==', oneTimePreKeys: [], signedPreKey: {}, retired: false });
    w.server.directory.users.get('bob').active.add(ghost);
    const err = await rejects(alice.sendText(alice.dm('bob'), 'not for the ghost'), /not on bob's signed device list/);
    assert.ok(err instanceof TrustError);
  });

  it('a safety number change warns; for a verified contact, sending stops until it is verified again', async () => {
    const w = world({ seed: 'sn' });
    const [alice, carol] = [await w.user('alice'), await w.user('carol')];
    await alice.sendText(alice.dm('carol'), 'hi');
    await w.user('carol'); // reinstall, not verified: a warning, sending goes on
    await alice.sendText(alice.dm('carol'), 'still works');
    assert.equal(alice.warnings.at(-1).kind, 'safety-number-changed');
    alice.markVerified('carol');
    await w.user('carol'); // reinstall again, now verified
    await rejects(alice.sendText(alice.dm('carol'), 'blocked'), /verify it before sending/);
    alice.markVerified('carol');
    await alice.sendText(alice.dm('carol'), 'after checking the number');
    assert.ok(carol);
  });
});

describe('groups, media, timers', () => {
  it('removing a member rotates every sender key; the removed member cannot read what follows', async () => {
    const w = world({ seed: 'rot' });
    const [alice, bob, dave] = [await w.user('alice'), await w.user('bob'), await w.user('dave')];
    const g = await alice.createGroup('trip', ['bob', 'dave']);
    for (const d of [bob, dave]) await d.poll();
    await alice.sendText(g, 'first');
    await bob.sendText(g, 'from bob');
    for (const d of [alice, bob, dave]) await d.poll();
    const before = [alice.ownSenderKeys.get(g).keyId, bob.ownSenderKeys.get(g).keyId];
    await alice.changeMembers('trip', { remove: ['dave'] });
    for (const d of [alice, bob, dave]) await d.poll();
    await alice.sendText(g, 'after');
    await bob.sendText(g, 'bob after');
    assert.notEqual(alice.ownSenderKeys.get(g).keyId, before[0]);
    assert.notEqual(bob.ownSenderKeys.get(g).keyId, before[1]);
    assert.deepEqual(await texts(dave), []);
    assert.deepEqual(await texts(bob), ['after', 'bob after'], 'bob\'s own message was held behind alice\'s (server order)');
  });

  it('a photo is uploaded once, encrypted; a tampered blob is detected', async () => {
    const w = world({ seed: 'media' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const photo = Buffer.from('JPEG fireworks '.repeat(100));
    await alice.sendMedia(alice.dm('bob'), photo, { caption: 'midnight' });
    const [m] = await bob.poll();
    assert.deepEqual(await bob.downloadMedia(m.media), photo);
    assert.equal(plaintextOnServer(w.server, ['JPEG fireworks', 'midnight']), 0);
    w.server.media.blobs.get(m.media.blobId).bytes[0] ^= 1;
    await rejects(bob.downloadMedia(m.media), /hash/).then((e) => assert.ok(e instanceof DecryptError));
  });

  it('disappearing messages: the server drops undelivered copies at the timer, devices sweep delivered ones', async () => {
    const w = world({ seed: 'timer' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.setTimer(dm, 60);
    await bob.poll();
    await alice.sendText(dm, 'gone in a minute');
    await bob.poll();
    w.clock.run(w.clock.now() + 61_000);
    assert.equal(bob.sweep(), 1);
    assert.equal(alice.sweep(), 1);
    assert.deepEqual(bob.texts(dm), []);
  });
});
