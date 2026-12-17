/**
 * Named regressions: each test guards against a specific bug that is easy
 * to reintroduce. The test name says which one.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { ConversationStore } from '../../src/conversations.js';
import { ConnectionHub } from '../../src/hub.js';
import { InboxLog } from '../../src/inbox.js';
import { PresenceTracker } from '../../src/presence.js';
import { ReceiptTracker } from '../../src/receipts.js';
import { SseParser, formatSse } from '../../src/sse.js';
import { makeChat, recorder } from '../../scripts/scenarios.js';

describe('bug regressions', () => {
  it('retried_send_with_same_client_msg_id_is_not_stored_twice', () => {
    // A lost acknowledgement makes the client resend; without the
    // idempotency key the same text appears twice with two seqs.
    const s = new ConversationStore();
    const { id } = s.openDirect('ana', 'bob');
    s.append(id, 'ana', { body: 'hi', clientMsgId: 'k' });
    s.append(id, 'ana', { body: 'hi', clientMsgId: 'k' });
    assert.equal(s.get(id).lastSeq, 1);
  });

  it('same_client_msg_id_from_two_senders_is_two_messages', () => {
    // Keying idempotency on clientMsgId alone would swallow bob's message
    // whenever his app happens to pick the same id as ana's.
    const s = new ConversationStore();
    const { id } = s.openDirect('ana', 'bob');
    s.append(id, 'ana', { body: 'from ana', clientMsgId: '1' });
    const bob = s.append(id, 'bob', { body: 'from bob', clientMsgId: '1' });
    assert.equal(bob.duplicate, false);
    assert.equal(bob.message.seq, 2);
  });

  it('direct_conversation_id_is_the_same_from_both_sides', () => {
    // dm:<opener>:<other> would give ana->bob and bob->ana two separate
    // histories for one relationship.
    const s = new ConversationStore();
    assert.equal(s.openDirect('bob', 'ana').id, s.openDirect('ana', 'bob').id);
  });

  it('late_read_receipt_does_not_move_watermark_backwards', () => {
    // Receipts arrive out of order; applying "read 2" after "read 5" would
    // turn messages 3-5 back to unread for the sender.
    const r = new ReceiptTracker();
    r.markRead('c', 'bob', 5);
    r.markRead('c', 'bob', 2);
    assert.equal(r.watermarks('c', 'bob').read, 5);
  });

  it('group_message_is_read_only_when_every_recipient_read_it', () => {
    // Taking the best recipient's status shows blue ticks after one of
    // three members opened the chat.
    const r = new ReceiptTracker();
    r.markRead('c', 'bob', 1);
    assert.equal(r.status({ conversationId: 'c', seq: 1, sender: 'ana' }, ['ana', 'bob', 'cara']).status, 'sent');
  });

  it('stale_cursor_ack_does_not_rewind_device_cursor', () => {
    // Two overlapping syncs ack 6 then (late) 3; rewinding to 3 makes the
    // device download entries 4-6 again on every sync.
    const inbox = new InboxLog();
    for (let i = 0; i < 6; i++) inbox.append('bob', { seq: i + 1 });
    inbox.ack('bob', 'phone', 6);
    inbox.ack('bob', 'phone', 3);
    assert.equal(inbox.cursor('bob', 'phone'), 6);
  });

  it('ack_beyond_latest_entry_is_rejected_so_future_messages_are_not_skipped', () => {
    const inbox = new InboxLog();
    inbox.append('bob', { seq: 1 });
    assert.throws(() => inbox.ack('bob', 'phone', 5));
    inbox.append('bob', { seq: 2 });
    assert.equal(inbox.sync('bob', 'phone').entries.length, 2);
  });

  it('presence_is_offline_exactly_at_the_timeout_not_one_ms_later', () => {
    // An off-by-one (<= instead of <) keeps a device alive one extra tick
    // and makes sweep and isOnline disagree at the boundary.
    const clock = new ManualClock(0);
    const p = new PresenceTracker({ clock, timeoutMs: 1000 });
    p.heartbeat('ana', 'phone');
    clock.set(1000);
    assert.equal(p.isOnline('ana'), false);
    assert.deepEqual(p.sweep(), ['ana']);
  });

  it('one_device_timing_out_does_not_take_a_user_with_another_live_device_offline', () => {
    const clock = new ManualClock(0);
    const p = new PresenceTracker({ clock, timeoutMs: 1000 });
    p.heartbeat('ana', 'phone');
    clock.set(900);
    p.heartbeat('ana', 'laptop');
    clock.set(1500);
    assert.deepEqual(p.sweep(), []);
    assert.equal(p.isOnline('ana'), true);
  });

  it('late_close_of_a_replaced_connection_does_not_unregister_the_new_one', () => {
    // The phone reconnects before the server noticed the old socket died;
    // the old socket's close handler then fires. Removing "the phone's
    // connection" instead of "this connection" drops the live stream.
    const hub = new ConnectionHub();
    const old = recorder();
    const fresh = recorder();
    hub.connect('bob', 'phone', old);
    hub.connect('bob', 'phone', fresh);
    hub.disconnect('bob', 'phone', old);
    assert.equal(hub.send('bob', { event: 'message', data: 1 }), 1);
    assert.equal(fresh.events.length, 1);
  });

  it('late_close_of_a_replaced_connection_does_not_mark_the_user_offline', () => {
    const { app } = makeChat();
    const old = recorder();
    const fresh = recorder();
    app.connect('bob', 'phone', old);
    app.connect('bob', 'phone', fresh);
    app.disconnect('bob', 'phone', old);
    assert.equal(app.presenceOf('bob').online, true);
  });

  it('retried_send_is_not_pushed_twice_to_connected_devices', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    const phone = recorder();
    app.connect('bob', 'phone', phone);
    app.send('ana', id, { body: 'x', clientMsgId: 'r' });
    app.send('ana', id, { body: 'x', clientMsgId: 'r' });
    assert.equal(phone.events.filter((e) => e.event === 'message').length, 1);
  });

  it('newline_in_sse_field_cannot_inject_a_second_event', () => {
    // An event name or id containing "\n\ndata: ..." would end the event
    // early and smuggle a forged event into the stream.
    const events = new SseParser().push(formatSse({ id: '1\n\ndata: {"forged":true}', event: 'message', data: { ok: true } }));
    assert.deepEqual(events.map((e) => e.data), [{ ok: true }]);
  });

  it('future_last_event_id_falls_back_to_cursor_instead_of_skipping_messages', () => {
    const { app } = makeChat();
    const { id } = app.openDirect('ana', 'bob');
    app.send('ana', id, { body: 'x', clientMsgId: '1' });
    const phone = recorder();
    app.connect('bob', 'phone', phone, { lastEventId: 1000 });
    assert.equal(phone.events.filter((e) => e.event === 'message').length, 1);
  });

  it('removed_member_stops_receiving_but_keeps_inbox_history', () => {
    const { app } = makeChat();
    const g = app.createGroup('ana', { name: 'T', members: ['bob'] });
    app.send('ana', g.id, { body: 'before', clientMsgId: '1' });
    app.removeMember('ana', g.id, 'bob');
    app.send('ana', g.id, { body: 'after', clientMsgId: '2' });
    assert.deepEqual(app.sync('bob', 'phone').entries.map((e) => e.body), ['before']);
  });
});
