/**
 * Named bug regressions. Each test reproduces a bug that a messenger can
 * (and real ones did, in some form) ship, shows the symptom where that is
 * cheap, and pins the fix. Two of them (crossed first messages, a session
 * overwritten while a bundle was fetched) were found by the real HTTP load
 * test of this lesson.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { GatewayCluster } from '../../src/gateway.js';
import { createLogger, MemorySink } from '../../src/log.js';
import { gatewaysScenario } from '../../scripts/scenarios.js';
import { messagesFor, plaintextOnServer, rejects, texts, world } from '../helpers.js';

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
