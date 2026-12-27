/**
 * Named bug regressions. Each test reproduces a bug that a messenger can
 * (and real ones did, in some form) ship, shows the symptom where that is
 * cheap, and pins the fix. Two of them (crossed first messages, a session
 * overwritten while a bundle was fetched) were found by the real HTTP load
 * test of this lesson; many of the others by a later review that asked of
 * every step: what if the connection is lost right here, and what if the
 * other side sends something else than our own client would?
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { GatewayCluster } from '../../src/gateway.js';
import { createLogger, MemorySink } from '../../src/log.js';
import { NetworkError } from '../../src/transport.js';
import { gatewaysScenario } from '../../scripts/scenarios.js';
import { messagesFor, plaintextOnServer, rejects, texts, world } from '../helpers.js';

/** The connection is lost during the next `times` calls of one transport method. */
function loseConnection(device, method, times = 1) {
  const real = device.transport[method].bind(device.transport);
  device.transport[method] = async (...args) => {
    if (times-- > 0) throw new NetworkError('connection lost');
    return real(...args);
  };
}

describe('bug regressions', () => {
  it('bug_stale_disconnect_unregisters_reconnected_device: a late disconnect from a dead gateway must not remove the new connection', () => {
    for (const fenced of [false, true]) {
      const c = new GatewayCluster({ count: 3, clock: new SimClock(0) });
      const first = c.connect('x.00000001', {});
      c.crash(first.gatewayId);
      c.connect('x.00000001', {});
      if (fenced) c.registry.unregister('x.00000001', first.gatewayId, first.epoch);
      else c.registry.unregisterUnfenced('x.00000001');
      assert.equal(c.route('x.00000001') !== null, fenced, fenced ? 'epochs: still routable' : 'the bug: the device looks offline');
    }
  });

  it('bug_removed_member_reads_new_group_messages_without_rotation: removal rotates the sender keys of everyone left', async () => {
    const w = world({ seed: 'bug-rot' });
    const [alice, bob, dave] = [await w.user('alice'), await w.user('bob'), await w.user('dave')];
    const g = await alice.createGroup('g1', ['bob', 'dave']);
    for (const d of [bob, dave]) await d.poll();
    await alice.sendText(g, 'before');
    for (const d of [bob, dave]) await d.poll();
    const daveKey = dave.peerSenderKeys.get(`${g}|${alice.deviceId}`);
    const oldKeyId = alice.ownSenderKeys.get(g).keyId;
    // The bug, shown: the old chain keeps working for anyone who has it.
    const leaked = alice.ownSenderKeys.get(g).encrypt(Buffer.from('{"k":"text","text":"still readable"}'));
    assert.match(daveKey.get(oldKeyId).decrypt(leaked).toString(), /still readable/);
    await alice.changeMembers('g1', { remove: ['dave'] });
    await bob.poll();
    await alice.sendText(g, 'after');
    const [entry] = messagesFor(w, bob);
    const shared = JSON.parse(Buffer.from(entry.shared, 'base64').toString());
    assert.notEqual(shared.keyId, oldKeyId);
    assert.throws(() => daveKey.get(oldKeyId).decrypt(shared), /unknown sender key id/);
  });

  it('bug_crossed_first_messages_break_decryption: two devices that start a session at the same moment both keep working', async () => {
    const w = world({ seed: 'bug-cross' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.sendText(dm, 'hi bob'); // both encrypt before either has received anything
    await bob.sendText(dm, 'hi alice');
    assert.deepEqual(await texts(bob), ['hi bob', 'hi alice']);
    assert.deepEqual(await texts(alice), ['hi alice']);
    for (let i = 0; i < 3; i++) {
      await alice.sendText(dm, `a${i}`);
      await bob.sendText(dm, `b${i}`);
    }
    await texts(bob);
    await texts(alice);
    assert.equal(alice.stats.decryptFailures + bob.stats.decryptFailures, 0);
    assert.deepEqual(bob.texts(dm).slice(-6), ['a0', 'b0', 'a1', 'b1', 'a2', 'b2']);
    assert.ok(alice.stats.sessionSwitches + bob.stats.sessionSwitches >= 1, 'one side switched to the other session');
  });

  it('bug_session_overwritten_while_fetching_bundle: a session that arrives during the bundle fetch is kept, not replaced', async () => {
    const w = world({ seed: 'bug-race' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.sendText(dm, 'first from alice');
    // Bob starts writing to Alice; Bob's bundle request is slow, and Alice's first message is processed meanwhile.
    let release;
    const gate = new Promise((resolve) => {
      release = resolve;
    });
    const bundles = bob.transport.bundles.bind(bob.transport);
    bob.transport.bundles = async (...args) => {
      const r = await bundles(...args);
      await gate;
      return r;
    };
    const sending = bob.sendText(dm, 'from bob');
    await new Promise((resolve) => setImmediate(resolve));
    await bob.poll();
    release();
    await sending;
    await alice.sendText(dm, 'second from alice'); // still carries Alice's X3DH header: no reply has arrived yet
    assert.deepEqual((await texts(alice)).filter((t) => t !== 'second from alice'), ['from bob']);
    assert.deepEqual(await texts(bob), ['second from alice']);
    assert.equal(bob.stats.decryptFailures, 0);
  });

  it('bug_one_time_prekey_served_twice: every bundle gets a different one-time pre-key, then none (fallback), never a repeat', async () => {
    const w = world({ seed: 'bug-opk' });
    const carol = await w.user('carol', { keys: 3 });
    const ids = [];
    for (let i = 0; i < 5; i++) ids.push(w.server.directory.bundles('carol').bundles[0].oneTimePreKey?.id ?? null);
    assert.deepEqual(ids.slice(3), [null, null]);
    assert.equal(new Set(ids.slice(0, 3)).size, 3);
    assert.ok(carol);
  });

  it('bug_ghost_device_accepted_without_signed_list: the client encrypts only to devices its account key signed', async () => {
    const w = world({ seed: 'bug-ghost' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'hello');
    const ghost = 'bob.deadbeef';
    w.server.directory.devices.set(ghost, { deviceId: ghost, userId: 'bob', ik: 'AA==', sk: 'AA==', oneTimePreKeys: [], signedPreKey: {}, retired: false });
    w.server.directory.users.get('bob').active.add(ghost);
    await rejects(alice.sendText(alice.dm('bob'), 'secret'), /not on bob's signed device list/);
    assert.equal(plaintextOnServer(w.server, ['secret']), 0);
    assert.ok(bob);
  });

  it('bug_client_clock_ordering: a conversation is ordered by the server sequence, not by phone clocks', async () => {
    const w = world({ seed: 'bug-clock' });
    const alice = await w.user('alice');
    const dave = await w.user('dave', { clockOffsetMs: -180_000 });
    const dm = alice.dm('dave');
    await alice.sendText(dm, 'who has the champagne?');
    await dave.poll();
    await dave.sendText(dm, 'I do!');
    const got = await alice.poll();
    const all = [...alice.convs.get(dm).messages];
    assert.deepEqual(all.map((m) => m.text), ['who has the champagne?', 'I do!']);
    assert.ok(got[0].sentAt < all[0].sentAt, 'by sentAt the answer would come before the question');
  });

  it('bug_lost_ack_duplicates_message: a redelivered entry is dropped by the device, not shown twice', async () => {
    const w = world({ seed: 'bug-ack' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'once');
    bob.transport.faults.loseAckRequests = 1;
    await bob.poll();
    await bob.poll();
    assert.deepEqual(bob.texts(alice.dm('bob')), ['once']);
  });

  it('bug_resend_after_lost_response_creates_second_message: the same client message id is stored once', async () => {
    const w = world({ seed: 'bug-resend' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    alice.transport.faults.loseSendResponses = 2;
    await alice.sendText(alice.dm('bob'), 'pay you back tomorrow');
    assert.deepEqual(await texts(bob), ['pay you back tomorrow']);
    assert.equal(w.server.stats.accepted, 1);
  });

  it('bug_expired_entry_blocks_later_messages: when a copy expires undelivered, the next one is relinked past it', async () => {
    for (const relink of [false, true]) {
      const w = world({ seed: `bug-exp-${relink}` });
      const [alice, bob] = [await w.user('alice'), await w.user('bob')];
      const dm = alice.dm('bob');
      await alice.setTimer(dm, 60);
      await bob.poll();
      await alice.sendText(dm, 'expires unread');
      w.clock.run(w.clock.now() + 61_000);
      if (relink) w.server.expire();
      else w.server.inbox.expire(w.clock.now()); // the bug: drop the entry, leave the chain pointing at it
      await alice.setTimer(dm, 0);
      await alice.sendText(dm, 'still here');
      const got = await texts(bob);
      assert.deepEqual(got.includes('still here'), relink, relink ? 'relinked: delivered' : 'the bug: held behind a gap forever');
    }
  });

  it('bug_several_expired_entries_block_later_messages: neighbours that expire in one sweep are all relinked', async () => {
    for (const unread of [2, 3]) {
      const w = world({ seed: `bug-exp-many-${unread}` });
      const [alice, bob] = [await w.user('alice'), await w.user('bob')];
      const dm = alice.dm('bob');
      await alice.setTimer(dm, 60);
      await bob.poll();
      for (let i = 0; i < unread; i++) await alice.sendText(dm, `expires ${i}`);
      w.clock.run(w.clock.now() + 61_000);
      w.server.expire();
      await alice.sendText(dm, 'still here');
      await alice.sendText(dm, 'and here');
      assert.deepEqual(await texts(bob), ['still here', 'and here']);
      assert.equal(bob.convs.get(dm).buffer.held, 0);
    }
  });

  it('bug_own_message_behind_expired_entry_blocks_the_conversation: a gap the server cannot close is let go by the device', async () => {
    const w = world({ seed: 'bug-exp-own' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.setTimer(dm, 60);
    await bob.poll();
    await alice.sendText(dm, 'expires unread');
    await bob.sendText(dm, 'from bob'); // the server linked it to the message that is about to expire
    w.clock.run(w.clock.now() + 61_000);
    w.server.expire();
    await alice.sendText(dm, 'later 1');
    assert.deepEqual([...(await texts(bob)), ...(await texts(bob))], ['from bob', 'later 1']);
    await alice.sendText(dm, 'later 2');
    assert.deepEqual(await texts(bob), ['later 2']);
  });

  it('bug_unanswered_send_blocks_the_conversation: when no answer ever comes, later messages still arrive, and a late retry finds its place', async () => {
    const w = world({ seed: 'bug-unanswered' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    bob.transport.faults.loseSendResponses = 5; // stored by the server, but Bob's app gives up
    await rejects(bob.sendContent(dm, { k: 'text', text: 'question', sentAt: 0 }, { clientMsgId: 'q-1' }), /response lost/);
    await alice.sendText(dm, 'answer');
    assert.deepEqual([...(await texts(bob)), ...(await texts(bob))], ['answer']);
    const retry = await bob.sendContent(dm, { k: 'text', text: 'question', sentAt: 0 }, { clientMsgId: 'q-1' });
    assert.equal(retry.deduped, true);
    assert.deepEqual(bob.texts(dm), ['question', 'answer']);
  });

  it('bug_expired_message_takes_the_sender_key_with_it: the message disappears, the key it carried still arrives', async () => {
    const w = world({ seed: 'bug-exp-key' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const g = await alice.createGroup('g1', ['bob']);
    await bob.poll();
    alice.conv(g).timerSec = 60;
    const { seq } = await alice.sendText(g, 'gone in a minute'); // carries alice's sender key for bob
    w.clock.run(w.clock.now() + 61_000);
    w.server.expire();
    assert.equal(w.server.inbox.bodies.size, 0, 'the message itself is gone');
    await alice.sendText(g, 'readable');
    assert.deepEqual(await texts(bob), ['readable']);
    assert.equal(bob.stats.decryptFailures, 0);
    await alice.poll();
    assert.equal(alice.status(g, seq), 'sent', 'a key is no delivery');
  });

  it('bug_sender_key_expired_after_30_days_is_never_sent_again: the sender hears of it and distributes the key again', async () => {
    const w = world({ seed: 'bug-exp-key30' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const g = await alice.createGroup('g1', ['bob']);
    await bob.poll();
    await alice.sendText(g, 'bob is on a long trip');
    w.clock.run(w.clock.now() + 31 * 86_400_000);
    w.server.expire();
    await alice.poll();
    await alice.sendText(g, 'welcome back');
    assert.deepEqual(await texts(bob), ['welcome back']);
  });

  it('bug_late_retry_counts_a_new_device_as_supplied: what the server did not store has not delivered a sender key', async () => {
    const w = world({ seed: 'bug-late-key' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const g = await alice.createGroup('g1', ['bob']);
    await bob.poll();
    alice.transport.faults.loseSendResponses = 5; // stored by the server, but Alice's app gives up
    await rejects(alice.sendText(g, 'one', { clientMsgId: 'm-1' }), /response lost/);
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    await alice.refreshUser('bob');
    assert.equal((await alice.sendText(g, 'one', { clientMsgId: 'm-1' })).deduped, true); // encrypted for the laptop too, and thrown away
    await alice.sendText(g, 'two');
    assert.deepEqual(await texts(bob), ['one', 'two']);
    assert.deepEqual(await texts(laptop), ['two']);
  });

  it('bug_connection_lost_at_first_contact_loses_the_message: nothing counts as delivered before the network part is through', async () => {
    const w = world({ seed: 'bug-first' });
    const [alice, bob, carol] = [await w.user('alice'), await w.user('bob'), await w.user('carol')];
    await carol.sendText(carol.dm('bob'), 'known');
    await bob.poll();
    await carol.sendText(carol.dm('bob'), 'before');
    await alice.sendText(alice.dm('bob'), 'hi, this is alice');
    loseConnection(bob, 'deviceList');
    await rejects(bob.poll(), /connection lost/);
    assert.deepEqual(await texts(bob), ['before', 'hi, this is alice'], 'the failed poll did not swallow what it had delivered, either');
  });

  it('bug_lost_history_download_blocks_the_new_device: one lost connection (or ack) does not cut the laptop off', async () => {
    const w = world({ seed: 'bug-hist' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.sendText(dm, 'before the laptop');
    await bob.poll();
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    await alice.sendText(dm, 'after the laptop');
    loseConnection(laptop, 'getMedia');
    await rejects(laptop.poll(), /connection lost/);
    laptop.transport.faults.loseAckRequests = 1;
    assert.deepEqual(await texts(laptop), ['after the laptop']);
    assert.deepEqual(await texts(laptop), [], 'the history entry comes again after the lost ack and is not opened twice');
    assert.deepEqual(laptop.texts(dm), ['before the laptop', 'after the laptop']);
    assert.equal(laptop.stats.decryptFailures, 0);
    assert.equal(w.server.inbox.depthOf('bob', laptop.deviceId), 0);
  });

  it('bug_expired_history_blob_blocks_the_new_device: history that is gone is noted, later messages arrive', async () => {
    const w = world({ seed: 'bug-hist-gone' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    w.server.media.blobs.clear();
    await alice.sendText(alice.dm('bob'), 'hello laptop');
    assert.deepEqual(await texts(laptop), ['hello laptop']);
    assert.deepEqual(laptop.warnings.map((x) => x.kind), ['history-unreadable']);
  });

  it('bug_malformed_body_stops_the_inbox: garbage from one sender is noted; what came before and after is returned', async () => {
    const w = world({ seed: 'bug-garbage' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    await alice.sendText(dm, 'before');
    const bodies = ['   ', 'null', '{"x":null,"h":{},"c":5}'];
    for (const [i, b] of bodies.entries()) {
      w.server.send(alice.deviceId, { conversationId: dm, clientMsgId: `bad-${i}`, devices: [{ deviceId: bob.deviceId, body: Buffer.from(b).toString('base64') }] });
    }
    await alice.sendContent(dm, { k: 'timer', timerSec: 'never' }); // well encrypted, but every reply would be refused with this timer
    await alice.sendText(dm, 'after');
    assert.deepEqual(await texts(bob), ['before', 'after']);
    assert.equal(bob.stats.decryptFailures, bodies.length + 1);
    await bob.sendText(dm, 'fine');
  });

  it('bug_garbage_first_message_burns_one_time_prekeys: a pre-key is deleted only once the message opened', async () => {
    const w = world({ seed: 'bug-burn' });
    const [alice, bob, mallory] = [await w.user('alice'), await w.user('bob', { keys: 2 }), await w.user('mallory')];
    for (const [i, opkId] of [...bob.prekeys.oneTime.keys()].entries()) {
      const x = { ik: mallory.identity.public.ik, ek: mallory.identity.public.ik, spkId: bob.prekeys.currentSigned, opkId };
      const body = Buffer.from(JSON.stringify({ x, h: { dh: x.ek, pn: 0, n: 0 }, c: 'AAAA'.repeat(8) })).toString('base64');
      w.server.send(mallory.deviceId, { conversationId: mallory.dm('bob'), clientMsgId: `g-${i}`, devices: [{ deviceId: bob.deviceId, body }] });
    }
    await bob.poll();
    assert.equal(bob.stats.decryptFailures, 2);
    await alice.sendText(alice.dm('bob'), 'can you read this?');
    const { opkId } = JSON.parse(Buffer.from(messagesFor(w, bob)[0].own, 'base64').toString()).x;
    assert.ok(bob.prekeys.oneTime.has(opkId));
    assert.deepEqual(await texts(bob), ['can you read this?']);
    assert.equal(bob.prekeys.oneTime.has(opkId), false, 'used once, then gone');
  });

  it('bug_drained_prekeys_are_never_topped_up: the device goes by the stock of the server, not by the keys it still holds', async () => {
    const w = world({ seed: 'bug-drain' });
    const bob = await w.user('bob');
    for (let i = 0; i < 20; i++) w.server.directory.bundles('bob'); // fetched, never used
    assert.equal(w.server.directory.preKeyCount(bob.deviceId), 0);
    await bob.poll();
    assert.equal(w.server.directory.preKeyCount(bob.deviceId), 20);
  });

  it('bug_unlinked_device_reads_new_group_messages: unlinking a device rotates the sender keys of its groups', async () => {
    const w = world({ seed: 'bug-unlink' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    await laptop.poll();
    const g = await alice.createGroup('g1', ['bob']);
    for (const d of [bob, laptop]) await d.poll();
    await alice.sendText(g, 'one');
    await bob.sendText(g, 'two');
    for (const d of [bob, laptop, alice]) await d.poll();
    const keyIds = [alice.ownSenderKeys.get(g).keyId, bob.ownSenderKeys.get(g).keyId];
    const stolen = [alice, bob].map((d) => laptop.peerSenderKeys.get(`${g}|${d.deviceId}`));
    await bob.unlink(laptop.deviceId); // the laptop was stolen; the thief may get hold of ciphertext
    await alice.sendText(g, 'new secret');
    await bob.sendText(g, 'mine too');
    for (const [i, d] of [bob, alice].entries()) {
      const shared = JSON.parse(Buffer.from(messagesFor(w, d)[0].shared, 'base64').toString());
      assert.notEqual(shared.keyId, keyIds[i]);
      assert.throws(() => stolen[i].get(keyIds[i]).decrypt(shared), /unknown sender key id/);
    }
    assert.deepEqual(await texts(bob), ['new secret', 'mine too']);
    assert.deepEqual(await texts(alice), ['mine too']);
  });

  it('bug_replayed_device_list_brings_back_an_unlinked_device: a list with a lower version is ignored', async () => {
    const w = world({ seed: 'bug-oldlist' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const laptop = w.mk('bob', { primary: false });
    await bob.link(laptop);
    const user = w.server.directory.users.get('bob');
    const old = user.list;
    await bob.unlink(laptop.deviceId);
    await alice.sendText(alice.dm('bob'), 'one');
    // The server (malicious now) serves the older list, whose signature is genuine.
    user.list = old;
    user.active.add(laptop.deviceId);
    w.server.directory.devices.get(laptop.deviceId).retired = false;
    await rejects(alice.sendText(alice.dm('bob'), 'secret'), /not on bob's signed device list/);
    assert.equal(alice.lists.get('bob').version, 3);
  });

  it('bug_message_shown_in_another_conversation: a ciphertext opens only where it was sent', async () => {
    const w = world({ seed: 'bug-move' });
    const [alice, bob, carol] = [await w.user('alice'), await w.user('bob'), await w.user('carol')];
    const g = await carol.createGroup('team', ['alice', 'bob']);
    await bob.poll();
    await alice.sendText(alice.dm('bob'), 'carol sings badly');
    const [entry] = w.server.inbox.fetch('bob', bob.deviceId);
    Object.assign(entry, { conversationId: g, seq: 2, prev: 1 }); // what a malicious server could do
    assert.deepEqual(await texts(bob), []);
    assert.deepEqual(bob.texts(g), []);
  });

  it('bug_added_member_cannot_send: the notice names all members, so a new (or returning) one can write at once', async () => {
    const w = world({ seed: 'bug-added' });
    const [alice, bob, eve] = [await w.user('alice'), await w.user('bob'), await w.user('eve')];
    const g = await alice.createGroup('g1', ['bob']);
    await bob.poll();
    await alice.changeMembers('g1', { add: ['eve'] });
    for (const d of [bob, eve]) await d.poll();
    assert.deepEqual([...eve.conv(g).members].sort(), ['alice', 'bob', 'eve']);
    await eve.sendText(g, 'hi all');
    assert.deepEqual(await texts(bob), ['hi all']);
    await alice.changeMembers('g1', { remove: ['bob'] });
    await alice.changeMembers('g1', { add: ['bob'] });
    await bob.poll();
    await bob.sendText(g, 'back again');
    for (const d of [alice, eve]) assert.equal((await texts(d)).at(-1), 'back again');
    // Removed and added while offline: bob's phone has not noticed and goes on with the sender key everyone has.
    await alice.changeMembers('g1', { remove: ['bob'] });
    await alice.changeMembers('g1', { add: ['bob'] });
    await bob.sendText(g, 'was I gone?');
    for (const d of [alice, eve]) assert.deepEqual(await texts(d), ['was I gone?']);
  });

  it('bug_group_send_fails_before_the_member_notice_arrives: the 409 names the members and the retry reaches exactly them', async () => {
    const w = world({ seed: 'bug-notice' });
    const [alice, bob, eve] = [await w.user('alice'), await w.user('bob'), await w.user('eve')];
    const g = await alice.createGroup('g1', ['bob']);
    await bob.poll();
    await bob.sendText(g, 'just us');
    await alice.poll();
    const oldKey = bob.ownSenderKeys.get(g).keyId;
    await alice.changeMembers('g1', { add: ['eve'] });
    assert.equal((await bob.sendText(g, 'hello eve')).attempts, 2); // bob has not fetched the notice
    assert.deepEqual(await texts(eve), ['hello eve']);
    assert.deepEqual(bob.warnings.map((x) => [x.kind, x.added]), [['members-changed', ['eve']]]);
    await alice.changeMembers('g1', { remove: ['eve'] });
    await bob.sendText(g, 'without eve');
    assert.notEqual(bob.ownSenderKeys.get(g).keyId, oldKey, 'and the key eve holds is replaced');
    assert.deepEqual(await texts(alice), ['hello eve', 'without eve']);
    assert.deepEqual(await texts(eve), []);
  });

  it('bug_second_group_send_overtakes_the_first: sends of one conversation go out one after another', async () => {
    const w = world({ seed: 'bug-overtake' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const g = await alice.createGroup('g1', ['bob']);
    await bob.poll();
    // The first request hangs on its way until the second one is through (or everything else has settled).
    const send = alice.transport.send.bind(alice.transport);
    let calls = 0;
    let secondIsThrough;
    const second = new Promise((resolve) => {
      secondIsThrough = resolve;
    });
    alice.transport.send = async (env) => {
      const n = ++calls;
      if (n === 1) await Promise.race([second, new Promise((resolve) => setImmediate(resolve))]);
      const r = await send(env);
      if (n === 2) secondIsThrough();
      return r;
    };
    await Promise.all([alice.sendText(g, 'first'), alice.sendText(g, 'second')]);
    assert.deepEqual(await texts(bob), ['first', 'second']);
    assert.equal(bob.stats.decryptFailures, 0);
  });

  it('bug_message_drained_by_our_own_send_is_not_returned: the next poll returns what an answer to our send released', async () => {
    const w = world({ seed: 'bug-drained' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    const send = bob.transport.send.bind(bob.transport);
    bob.transport.send = async (env) => {
      const r = await send(env);
      await alice.sendText(dm, 'quick reply'); // arrives before the answer to our own send
      assert.deepEqual(await texts(bob), []);
      return r;
    };
    await bob.sendText(dm, 'question');
    assert.deepEqual(await texts(bob), ['quick reply']);
  });

  it('bug_expired_lease_drops_devices_of_a_restarted_gateway: the lease is fenced by the epochs at the crash', () => {
    const clock = new SimClock(0);
    const c = new GatewayCluster({ count: 1, clock, leaseMs: 10_000 });
    for (const id of ['x.00000001', 'y.00000001']) c.connect(id, {});
    c.crash('gw-0');
    clock.run(300);
    c.restart('gw-0');
    c.connect('x.00000001', {}); // back on the same gateway; y never comes back
    clock.run(20_000);
    assert.ok(c.route('x.00000001'), 'still routable after the old lease ran out');
    assert.equal(c.registry.lookup('y.00000001'), null);
  });

  it('bug_lost_push_is_never_repeated: a wake-up nobody reacted to is asked for again an hour later', async () => {
    const wakes = [];
    const w = world({ seed: 'bug-wake', onWake: (d) => wakes.push(d) });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    for (const minutes of [0, 30, 31, 30]) { // at 0:00, 0:30, 1:01 and 1:31
      w.clock.run(w.clock.now() + minutes * 60_000);
      await alice.sendText(alice.dm('bob'), 'are you there?');
    }
    assert.deepEqual(wakes, [bob.deviceId, bob.deviceId]);
  });

  it('bug_public_device_list_buys_a_token: registering a known device again needs a signature by its own key', async () => {
    const w = world({ seed: 'bug-token' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dir = w.server.directory;
    const stolen = { deviceList: dir.deviceList('bob'), deviceId: bob.deviceId, signedPreKey: dir.bundles('bob').bundles[0].signedPreKey, oneTimePreKeys: [] }; // all of it public
    assert.throws(() => dir.register(stolen), (e) => e.status === 409);
    assert.throws(() => dir.register({ ...stolen, proof: stolen.signedPreKey.sig }), (e) => e.status === 409);
    await bob.register(); // the device itself may: the answer to its first try was lost
    await alice.sendText(alice.dm('bob'), 'for bob only');
    assert.deepEqual(await texts(bob), ['for bob only']);
    assert.equal(dir.stats.registered, 2);
  });

  it('bug_repeated_registration_serves_a_prekey_twice: a one-time key that was handed out does not come back', async () => {
    const w = world({ seed: 'bug-again' });
    const [alice, carol] = [await w.user('alice'), await w.user('carol')];
    const bob = w.mk('bob');
    const register = bob.transport.register.bind(bob.transport);
    let tries = 0;
    bob.transport.register = async (p) => {
      const r = await register(p);
      if (++tries === 1) throw new NetworkError('response lost');
      return r;
    };
    await rejects(bob.register(), /response lost/);
    await alice.sendText(alice.dm('bob'), 'from alice'); // the server has bob already and hands out his first key
    await bob.register();
    await carol.sendText(carol.dm('bob'), 'from carol');
    assert.deepEqual(await texts(bob), ['from alice', 'from carol']);
  });

  it('bug_stranger_takes_over_a_user: a new account key for an existing user needs proof of ownership', async () => {
    const w = world({ seed: 'bug-takeover' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'important');
    const stranger = w.mk('bob');
    const payload = { deviceList: stranger.account.signList([{ deviceId: stranger.deviceId, ...stranger.identity.public }]), deviceId: stranger.deviceId, ...stranger.prekeys.upload() };
    assert.throws(() => w.server.directory.register(payload), (e) => e.status === 403);
    assert.deepEqual(await texts(bob), ['important']);
    assert.deepEqual(w.server.directory.register(payload, { ownerVerified: true }).retired, [bob.deviceId]);
  });

  it('bug_member_with_a_broken_prekey_stops_the_group: the directory refuses keys that no sender could use', async () => {
    const w = world({ seed: 'bug-badkey' });
    const [alice, eve] = [await w.user('alice'), w.mk('eve')];
    const good = eve.prekeys.upload();
    const zero = Buffer.alloc(32).toString('base64');
    const deviceList = eve.account.signList([{ deviceId: eve.deviceId, ...eve.identity.public }]);
    for (const bad of [
      { signedPreKey: { ...good.signedPreKey, sig: 'AA==' } }, { signedPreKey: { ...good.signedPreKey, id: 'x' } },
      { oneTimePreKeys: [{ id: 2, pub: zero }] }, { oneTimePreKeys: [{ id: 2, pub: 'AA==' }] }, { oneTimePreKeys: [null] },
    ]) assert.throws(() => w.server.directory.register({ deviceList, deviceId: eve.deviceId, ...good, ...bad }), (e) => e.status === 400, JSON.stringify(bad).slice(0, 60));
    assert.throws(() => w.server.directory.uploadPreKeys(alice.deviceId, { signedPreKey: good.signedPreKey }), (e) => e.status === 400, 'signed by another device');
  });

  it('bug_listed_but_unregistered_device_stops_every_send: senders leave out a device the server has no keys of', async () => {
    const w = world({ seed: 'bug-unregistered' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const tablet = w.mk('bob', { primary: false }); // on the list, but its registration never got through
    await bob.transport.updateList(bob.account.signList([...bob.account.devices, { deviceId: tablet.deviceId, ...tablet.identity.public }]));
    assert.equal((await alice.sendText(alice.dm('bob'), 'hi')).recipients, 1);
    assert.deepEqual(await texts(bob), ['hi']);
  });

  it('bug_retried_link_lists_the_device_twice: a second try after a lost answer gives a list everyone can use', async () => {
    const w = world({ seed: 'bug-link' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const laptop = w.mk('bob', { primary: false });
    const register = laptop.transport.register.bind(laptop.transport);
    let tries = 0;
    laptop.transport.register = async (p) => {
      const r = await register(p);
      if (++tries === 1) throw new NetworkError('response lost');
      return r;
    };
    await rejects(bob.link(laptop), /response lost/);
    await bob.link(laptop);
    assert.equal(bob.lists.get('bob').devices.length, 2);
    await alice.sendText(alice.dm('bob'), 'to both');
    for (const d of [bob, laptop]) assert.deepEqual(await texts(d), ['to both']);
  });

  it('bug_lost_read_receipt_is_never_sent_again: messages count as reported once the server knows', async () => {
    const w = world({ seed: 'bug-read' });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    const dm = alice.dm('bob');
    const { seq } = await alice.sendText(dm, 'read me');
    await bob.poll();
    loseConnection(bob, 'markRead');
    await rejects(bob.markRead(dm), /connection lost/);
    await bob.markRead(dm);
    await alice.poll();
    assert.equal(alice.status(dm, seq), 'read');
    // After a long trip there is more to report than one request may carry.
    bob.convs.get(dm).messages.push(...Array.from({ length: 1_500 }, (_, i) => ({ seq: seq + 1 + i, from: 'alice' })));
    await bob.markRead(dm);
    assert.ok(bob.convs.get(dm).messages.every((m) => m.readSent));
  });

  it('bug_fixed_reconnect_storm_never_recovers: synchronised 1 s retries keep the budget below zero; full jitter recovers', async () => {
    const { storms } = await gatewaysScenario();
    const fixed = storms.find((s) => s.policy === 'fixed' && s.refusalDebtSec === 1);
    const jitter = storms.find((s) => s.policy === 'full-jitter' && s.refusalDebtSec === 1);
    assert.ok(fixed.reconnected < fixed.dropped / 10, `fixed: ${fixed.reconnected} of ${fixed.dropped} back`);
    assert.equal(jitter.reconnected, jitter.dropped);
  });

  it('bug_push_payload_leaks_content: a wake-up says only "wake", never who wrote or what', async () => {
    const wakes = [];
    const w = world({ seed: 'bug-push', onWake: (d, p) => wakes.push(JSON.stringify(p)) });
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'surprise party for carol');
    assert.deepEqual(wakes, ['{"type":"wake","collapseKey":"inbox"}']);
    assert.ok(bob);
  });

  it('bug_logs_contain_message_text: the logger drops every field that is not on the allow list', () => {
    const sink = new MemorySink();
    createLogger({ sink: sink.sink }).info('send', { requestId: 'r', text: 'the password is hunter2', body: 'Y2lwaGVy', message: 'hello' });
    assert.equal(sink.lines.join('').includes('hunter2'), false);
    assert.equal(sink.lines.join('').includes('hello'), false);
  });
});
