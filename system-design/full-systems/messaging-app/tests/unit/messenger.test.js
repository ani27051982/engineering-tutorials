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
import { mulberry32 } from '../../src/clock.js';
import { b64, DecryptError } from '../../src/crypto.js';
import { TrustError } from '../../src/device.js';
import { MAX_GROUP_SIZE } from '../../src/service.js';
import { NetworkError } from '../../src/transport.js';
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

describe('exactly once, in order, whatever gets lost', () => {
  it('random sends, polls, lost requests, lost answers, lost acks and expiring copies: nothing twice, nothing out of order, nothing stuck', async () => {
    for (let seed = 1; seed <= 15; seed++) {
      const r = mulberry32(seed);
      const w = world({ seed: `random-${seed}` });
      const phones = [await w.user('alice'), await w.user('bob'), await w.user('carol')];
      const laptop = w.mk('bob', { primary: false });
      await phones[1].link(laptop);
      const devices = [...phones, laptop];
      const g = await phones[0].createGroup('trio', ['bob', 'carol']);
      for (const d of devices) await d.poll();
      const convs = [g, phones[0].dm('bob')];
      const mayUse = (d, c) => c === g || d.userId !== 'carol';
      // Every call may be lost on the way there or on the way back.
      let faults = true;
      const answers = new Map(devices.map((d) => [d, []])); // what the app got from poll()
      for (const d of devices) {
        for (const method of ['send', 'poll', 'ack', 'deviceList', 'bundles', 'uploadPreKeys']) {
          const real = d.transport[method].bind(d.transport);
          d.transport[method] = async (...args) => {
            if (faults && r() < 0.06) throw new NetworkError(`${method}: request lost`);
            const answer = await real(...args);
            if (faults && r() < 0.06) throw new NetworkError(`${method}: answer lost`);
            return answer;
          };
        }
      }
      const poll = async (d) => answers.get(d).push(...(await d.poll({ max: 1 + Math.floor(r() * 5) }).catch((err) => (err.network ? [] : Promise.reject(err)))));
      const sent = []; // {conv, text, from, permanent}
      for (let i = 0; i < 120; i++) {
        const d = devices[Math.floor(r() * devices.length)];
        if (r() < 0.45) {
          const conv = convs.filter((c) => mayUse(d, c))[Math.floor(r() * 2) % (d.userId === 'carol' ? 1 : 2)];
          const id = `m-${seed}-${i}`;
          const content = { k: 'text', text: id, sentAt: 0 };
          // One in four expires after a minute, the others live 30 days.
          d.conv(conv).timerSec = r() < 0.25 ? 60 : 0;
          const entry = { conv, text: id, from: d, permanent: d.conv(conv).timerSec === 0 };
          for (let tries = 0; ; tries++) {
            try {
              await d.sendContent(conv, content, { clientMsgId: id });
              sent.push(entry);
              break;
            } catch (err) {
              if (!err.network) throw err;
              if (tries >= 20) throw new Error('this many losses in a row cannot happen with this seed');
            }
          }
        } else if (r() < 0.8) await poll(d);
        else {
          w.clock.run(w.clock.now() + 20_000);
          w.server.expire();
        }
      }
      faults = false;
      for (let i = 0; i < 60; i++) for (const d of devices) await poll(d);
      for (const d of devices) {
        const label = `seed ${seed}, ${d.deviceId}`;
        assert.equal(d.stats.decryptFailures, 0, label);
        assert.equal(w.server.inbox.depthOf(d.userId, d.deviceId), 0, label);
        for (const conv of convs.filter((c) => mayUse(d, c))) {
          const c = d.conv(conv);
          assert.equal(c.buffer.held, 0, `${label}: nothing waits behind a gap in ${conv}`);
          const seqs = c.messages.map((m) => m.seq);
          assert.deepEqual(seqs, [...new Set(seqs)].sort((a, b) => a - b), `${label}: strictly in order`);
          const have = new Set(d.texts(conv));
          for (const s of sent) if (s.conv === conv && (s.permanent || s.from === d)) assert.ok(have.has(s.text), `${label}: ${s.text} is missing`);
        }
        const returned = answers.get(d).filter((m) => m.fromDevice !== d.deviceId).map((m) => `${m.conversationId}#${m.seq}`);
        assert.equal(new Set(returned).size, returned.length, `${label}: poll() returned a message twice`);
        const stored = convs.flatMap((conv) => d.conv(conv).messages.filter((m) => m.text && m.fromDevice !== d.deviceId).map((m) => `${conv}#${m.seq}`));
        assert.deepEqual([...returned].sort(), stored.sort(), `${label}: poll() returned every message of the others`);
      }
    }
  });
});

describe('a request that got lost leaves the device able to go on', () => {
  it('an unlink that never reached the server stops no send, and a second try unlinks', async () => {
    const w = world({ seed: 'lost-unlink' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    const updateList = bob.transport.updateList.bind(bob.transport);
    bob.transport.updateList = async () => {
      bob.transport.updateList = updateList;
      throw new NetworkError('request lost');
    };
    await rejects(bob.unlink(laptop.deviceId), /request lost/);
    await bob.sendText(bob.dm('alice'), 'still linked');
    assert.deepEqual((await bob.unlink(laptop.deviceId)).retired, [laptop.deviceId]);
    await bob.sendText(bob.dm('alice'), 'unlinked');
    assert.deepEqual((await alice.poll()).map((m) => m.text), ['still linked', 'unlinked']);
  });

  it('a timer whose answer comes late does not undo a newer timer', async () => {
    const w = world({ seed: 'late-timer' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    const minute = { k: 'timer', timerSec: 60, sentAt: 0 };
    bob.transport.faults.loseSendResponses = 5;
    await rejects(bob.sendContent(dm, minute, { clientMsgId: 't-1' }), /response lost/);
    await alice.poll();
    await alice.setTimer(dm, 3_600);
    for (let i = 0; i < 2; i++) await bob.poll();
    await bob.sendContent(dm, minute, { clientMsgId: 't-1' });
    assert.deepEqual([alice, bob].map((d) => d.conv(dm).timerSec), [3_600, 3_600]);
  });
});

describe('what the server keeps, and for how long', () => {
  it('a timer shortens the 30 days of an undelivered copy, it never makes them longer', async () => {
    const w = world({ seed: 'ttl' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.setTimer(dm, 90 * 86_400);
    await bob.poll();
    await alice.sendText(dm, 'three months');
    w.clock.run(w.clock.now() + 30 * 86_400_000);
    w.server.expire();
    assert.equal(messagesFor(w, bob).length, 0);
    await rejects(alice.setTimer(dm, 90 * 86_400 + 1), /0 to 90 days/);
  });

  it('a group message that nobody receives leaves no body behind', async () => {
    const w = world({ seed: 'alone' });
    const alice = await w.user('alice');
    const g = await alice.createGroup('me', []);
    await alice.sendText(g, 'note to self');
    assert.equal(w.server.inbox.bodies.size, 0);
  });

  it('unlinking a device removes its inbox, its cursors, its connection epoch and its pending wake-up', async () => {
    const w = world({ seed: 'retire' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    w.server.connect(laptop.deviceId);
    w.server.disconnect(laptop.deviceId, w.server.gateways.registry.lookup(laptop.deviceId).gatewayId, 1);
    await alice.sendText(alice.dm('bob'), 'x');
    assert.ok(w.server.push.pending.has(laptop.deviceId));
    await bob.unlink(laptop.deviceId);
    assert.equal(w.server.inbox.depthOf('bob', laptop.deviceId), 0);
    assert.deepEqual([...w.server.cursor.keys()].filter((k) => k.startsWith(laptop.deviceId)), []);
    assert.equal(w.server.push.pending.has(laptop.deviceId), false);
    assert.equal(w.server.gateways.registry.epochs.has(laptop.deviceId), false);
  });

  it('the size limit of a group counts the members after the change, not the names in the request', async () => {
    const w = world({ seed: 'full' });
    const alice = await w.user('alice');
    const ids = Array.from({ length: MAX_GROUP_SIZE }, (_, i) => `m${i}`);
    for (const userId of ids) w.server.directory.users.set(userId, { userId, active: new Set(), contacts: new Set() });
    w.server.createGroup(alice.deviceId, { groupId: 'full', members: ids.slice(1) });
    const members = () => w.server.conversations.get('g:full').members.size;
    assert.equal(members(), MAX_GROUP_SIZE);
    w.server.changeMembers(alice.deviceId, 'full', { add: ['m1'] }); // in already
    w.server.changeMembers(alice.deviceId, 'full', { add: ['m0'], remove: ['m1'] }); // a swap
    assert.equal(members(), MAX_GROUP_SIZE);
    assert.throws(() => w.server.changeMembers(alice.deviceId, 'full', { add: ['m1'] }), (e) => e.status === 400);
    assert.equal(members(), MAX_GROUP_SIZE);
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
