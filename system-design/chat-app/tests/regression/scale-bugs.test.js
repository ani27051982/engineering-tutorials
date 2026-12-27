/**
 * Named regressions for the scaled backbone (gateways, partitions, fan-out,
 * client guarantees, presence at scale). Each test name says which bug it
 * guards against.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { DeviceClient, OutgoingQueue } from '../../src/device.js';
import { DeliveryService } from '../../src/fanout.js';
import { Gateway, Router, SessionRegistry } from '../../src/gateway.js';
import { PartitionedMessageStore, StaleEpochError } from '../../src/partitioning.js';
import { HeartbeatCoalescer } from '../../src/presence-scale.js';
import { ReadAggregator } from '../../src/receipt-aggregation.js';
import { CONFIGS, WORKLOAD, simulate } from '../../src/simulation.js';

function backbone(threshold = 3) {
  const registry = new SessionRegistry();
  const gateways = new Map(['g0', 'g1'].map((id) => [id, new Gateway(id, { registry })]));
  const store = new PartitionedMessageStore({ partitions: 4, clock: new ManualClock(0) });
  const service = new DeliveryService({ store, router: new Router({ registry, gateways }), threshold });
  return { registry, gateways, store, service };
}

describe('scale bug regressions', () => {
  it('stale_leader_cannot_assign_a_seq_after_failover', () => {
    // A leader paused by GC wakes up after a failover; without the epoch
    // check its write would take a seq the new leader also hands out.
    const s = new PartitionedMessageStore({ partitions: 1, clock: new ManualClock(0) });
    s.append('g', 'a', { body: '1', clientMsgId: '1' });
    const old = s.leaderHandle('p0');
    s.failover('p0');
    assert.throws(() => old.append('g', 'b', { body: 'x', clientMsgId: 'x' }), StaleEpochError);
    assert.equal(s.lastSeq('g'), 1);
  });

  it('late_unregister_from_dead_gateway_keeps_the_new_session', () => {
    // The device moved to g1; the old connection's close (or a cleanup on
    // g0) arriving afterwards must not remove the new registry entry.
    const { registry, gateways } = backbone();
    const old = gateways.get('g0').connect('ana', 'phone', { send() {}, close() {} });
    gateways.get('g1').connect('ana', 'phone', { send() {}, close() {} });
    assert.equal(gateways.get('g0').disconnect('ana', 'phone', old), false);
    assert.equal(registry.unregister('ana', 'phone', old), false);
    assert.equal(registry.lookup('ana')[0].gateway, 'g1');
  });

  it('health_check_does_not_drop_sessions_that_already_moved', () => {
    const { registry } = backbone();
    registry.register('ana', 'phone', 'g0');
    registry.register('ana', 'phone', 'g1'); // reconnected before the health check ran
    assert.equal(registry.dropGateway('g0'), 0);
    assert.equal(registry.lookup('ana').length, 1);
  });

  it('replay_overlapping_live_push_is_delivered_once', () => {
    // Register first, replay second: a message stored in between arrives
    // both ways. Only the client's dedupe keeps it single.
    const { gateways, service } = backbone();
    const app = [];
    const bob = new DeviceClient('bob', 'phone', { onDeliver: (m) => app.push(m.id) });
    service.createConversation('dm', ['ana', 'bob']);
    service.send('ana', 'a', 'dm', { body: '1', clientMsgId: '1' });
    gateways.get('g0').connect('bob', 'phone', { send: (e) => bob.receive(e.data), close() {} });
    service.send('ana', 'a', 'dm', { body: '2', clientMsgId: '2' }); // pushed live
    for (const m of service.resume('bob', {}).messages) bob.receive(m); // replays 1 and 2
    assert.deepEqual(app, ['dm:1', 'dm:2']);
    assert.equal(bob.stats.duplicates, 1);
  });

  it('message_after_a_gap_is_held_until_the_gap_fills', () => {
    // seq 3 pushed live while seq 2 went to a dead gateway: showing 3
    // first would put the conversation out of order on this device.
    const app = [];
    const c = new DeviceClient('bob', 'phone', { onDeliver: (m) => app.push(m.seq) });
    c.receive({ conversationId: 'g', seq: 1 });
    assert.equal(c.receive({ conversationId: 'g', seq: 3 }), 'held');
    assert.deepEqual(app, [1]);
    c.receive({ conversationId: 'g', seq: 2 });
    assert.deepEqual(app, [1, 2, 3]);
  });

  it('retry_after_lost_ack_does_not_fan_out_twice', () => {
    const { service } = backbone();
    service.createConversation('dm', ['ana', 'bob']);
    service.send('ana', 'a', 'dm', { body: 'hi', clientMsgId: 'k' });
    const retry = service.send('ana', 'a', 'dm', { body: 'hi', clientMsgId: 'k' });
    assert.equal(retry.duplicate, true);
    assert.equal(retry.inboxWrites, 0);
    assert.equal(service.inboxes.latest('bob'), 1);
  });

  it('group_growing_past_threshold_keeps_its_history_reachable_on_resume', () => {
    // If the mode followed the current size, a group that grew and shrank
    // back would have messages in no inbox and a resume would skip them.
    const { service } = backbone(3);
    service.createConversation('team', ['ana', 'bob', 'cara']);
    service.send('ana', 'a', 'team', { body: '1', clientMsgId: '1' });
    service.addMember('team', 'dan'); // 4 > 3: fan-out on read from now on
    service.send('ana', 'a', 'team', { body: '2', clientMsgId: '2' });
    assert.equal(service.modeOf('team'), 'read');
    const r = service.resume('bob', { inboxCursor: 1, cursors: { team: 1 } });
    assert.deepEqual(r.messages.map((m) => m.seq), [2]);
    assert.deepEqual(service.resume('dan', {}).messages.map((m) => m.seq), [1, 2]);
  });

  it('resume_with_a_cut_page_keeps_the_old_inbox_cursor', () => {
    const { service } = backbone();
    service.createConversation('dm', ['ana', 'bob']);
    for (let i = 0; i < 3; i++) service.send('ana', 'a', 'dm', { body: String(i), clientMsgId: String(i) });
    assert.equal(service.resume('bob', {}, { limit: 1 }).inboxCursor, 0);
  });

  it('moved_conversation_is_not_resurrected_on_a_recovered_replica', () => {
    const s = new PartitionedMessageStore({ partitions: 2, clock: new ManualClock(0) });
    s.append('hot', 'a', { body: '1', clientMsgId: '1' });
    const from = s.partitionOf('hot');
    s.pin('hot', 'p-hot');
    s.failover(from);
    s.recover(from); // rebuilt from the log, which holds the move marker
    s.failover(from);
    s.failover(from);
    s.recover(from);
    assert.equal(s.conversationsByPartition()[from], 0);
    assert.deepEqual(s.replicas(from).map((r) => r.conversations), [[], [], []], 'no replica of the old partition holds it');
    assert.equal(s.read('hot').messages.length, 1);
  });

  it('read_receipt_count_never_goes_down_when_an_old_read_arrives_late', () => {
    const agg = new ReadAggregator({ clock: new ManualClock(0) });
    agg.track('big', ['a', 'b']);
    agg.markRead('big', 'a', 5);
    agg.markRead('big', 'a', 3); // a late, older read from another device
    assert.equal(agg.readCount('big', 5), 1);
  });

  it('coalescer_sends_each_device_once_per_batch', () => {
    const c = new HeartbeatCoalescer('g0');
    for (let i = 0; i < 5; i++) c.beat('ana', 'phone');
    assert.equal(c.flush().entries.length, 1);
  });

  it('gateway_crash_loses_no_message_and_delivers_no_duplicate_without_jitter', () => {
    // The harshest small run: synchronised reconnects, rejected handshakes,
    // lost acks and pushes to a dead gateway.
    const small = { ...WORKLOAD, users: 200, directConversations: 200, smallGroups: 40, largeGroups: 1, largeGroupSize: 120, messagesPerSec: 150, durationSec: 5, crashAtSec: 2, gwHandshakeMs: 50 };
    const r = simulate(CONFIGS[1], small);
    assert.ok(r.rejectedHandshakes > 0, 'the storm must actually happen');
    assert.equal(r.lostMessages, 0);
    assert.equal(r.duplicatesToApp, 0);
    assert.equal(r.outOfOrder, 0);
    assert.equal(r.unackedAtEnd, 0);
  });

  it('adding_an_existing_partition_again_does_not_replace_it_with_an_empty_one', () => {
    const s = new PartitionedMessageStore({ partitions: 2, clock: new ManualClock(0) });
    for (let i = 0; i < 20; i++) s.append(`c${i}`, 'a', { body: 'x', clientMsgId: '1' });
    s.pin('c0', 'p-hot');
    assert.throws(() => s.addPartition('p1'), /already exists/);
    assert.throws(() => s.addPartition('p-hot'), /already exists/, 'a pinned partition is not on the ring, but it exists');
    for (let i = 0; i < 20; i++) assert.equal(s.lastSeq(`c${i}`), 1);
  });

  it('failover_never_promotes_a_dead_replica_and_cuts_acknowledged_messages', () => {
    const s = new PartitionedMessageStore({ partitions: 1, clock: new ManualClock(0) });
    const send = (id) => s.append('g', 'a', { body: id, clientMsgId: id });
    send('1');
    s.failover('p0');
    send('2');
    send('3');
    s.failover('p0'); // one replica left, and it has all three messages
    assert.throws(() => s.failover('p0'), { status: 503 });
    assert.equal(s.epochOf('p0'), 3, 'nothing changed');
    s.recover('p0');
    assert.equal(s.lastSeq('g'), 3);
  });

  it('message_sent_after_an_app_restart_is_not_taken_for_an_old_retry', () => {
    // A counter that starts at 1 again gives the new message the id of the
    // first one: the store answers "duplicate" and the text is never stored.
    const { service } = backbone();
    service.createConversation('dm', ['ana', 'bob']);
    for (const text of ['hello', 'call me, urgent']) {
      const queue = new OutgoingQueue('ana.phone'); // a new queue per app start
      const r = service.send('ana', 'ana.phone', 'dm', queue.enqueue('dm', text));
      assert.equal(r.duplicate, false, text);
      assert.equal(r.message.body, text);
    }
  });

  it('read_counts_of_older_messages_are_sent_when_many_change_at_once', () => {
    // Sending only the newest 50 seqs and clearing the rest leaves the
    // senders of the older messages with a wrong count for good.
    const agg = new ReadAggregator({ clock: new ManualClock(0), maxSeqsPerEvent: 50 });
    agg.track('big', ['a', 'b']);
    agg.markRead('big', 'a', 120);
    const events = agg.flush();
    assert.deepEqual(events.map((e) => [e.counts[0].seq, e.counts.at(-1).seq]), [[71, 120], [21, 70], [1, 20]]);
    assert.ok(events.every((e) => e.counts.every((c) => c.readBy === 1)));
    assert.deepEqual(agg.flush(), []);
  });
});
