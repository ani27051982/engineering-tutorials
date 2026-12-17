/**
 * Unit tests for inbox.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ChatError } from '../../src/errors.js';
import { InboxLog, MAX_SYNC_BATCH } from '../../src/inbox.js';

const status = (code) => (err) => err instanceof ChatError && err.status === code;
const filled = (n) => {
  const inbox = new InboxLog();
  for (let i = 1; i <= n; i++) inbox.append('bob', { conversationId: 'c', seq: i, sender: 'ana' });
  return inbox;
};

describe('InboxLog', () => {
  it('numbers entries per user', () => {
    const inbox = new InboxLog();
    assert.equal(inbox.append('bob', { seq: 9 }).inboxSeq, 1);
    assert.equal(inbox.append('bob', { seq: 10 }).inboxSeq, 2);
    assert.equal(inbox.append('cara', { seq: 9 }).inboxSeq, 1);
    assert.equal(inbox.latest('bob'), 2);
    assert.equal(inbox.latest('nobody'), 0);
  });

  it('syncs from the device cursor in batches', () => {
    const inbox = filled(5);
    const first = inbox.sync('bob', 'phone', 2);
    assert.deepEqual(first.entries.map((e) => e.inboxSeq), [1, 2]);
    assert.equal(first.nextCursor, 2);
    assert.equal(first.hasMore, true);
    assert.deepEqual(inbox.sync('bob', 'phone', 2).entries.map((e) => e.inboxSeq), [1, 2], 'no ack, same batch');
    inbox.ack('bob', 'phone', 2);
    assert.deepEqual(inbox.sync('bob', 'phone', 10).entries.map((e) => e.inboxSeq), [3, 4, 5]);
  });

  it('keeps one cursor per device', () => {
    const inbox = filled(3);
    inbox.ack('bob', 'phone', 3);
    assert.equal(inbox.cursor('bob', 'phone'), 3);
    assert.equal(inbox.cursor('bob', 'laptop'), 0);
    assert.equal(inbox.sync('bob', 'laptop').entries.length, 3);
    assert.equal(inbox.sync('bob', 'phone').entries.length, 0);
  });

  it('ignores lower acks and rejects impossible ones', () => {
    const inbox = filled(4);
    assert.equal(inbox.ack('bob', 'phone', 3), 3);
    assert.equal(inbox.ack('bob', 'phone', 1), 3);
    assert.throws(() => inbox.ack('bob', 'phone', 5), status(400));
    assert.throws(() => inbox.ack('bob', 'phone', -1), status(400));
    assert.throws(() => inbox.ack('bob', 'phone', 1.5), status(400));
  });

  it('validates the batch size and handles an empty inbox', () => {
    const inbox = new InboxLog();
    assert.deepEqual(inbox.sync('bob', 'phone'), { entries: [], nextCursor: 0, hasMore: false });
    assert.throws(() => inbox.read('bob', 0, 0), status(400));
    assert.throws(() => inbox.read('bob', 0, MAX_SYNC_BATCH + 1), status(400));
  });
});
