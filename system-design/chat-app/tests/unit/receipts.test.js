/**
 * Unit tests for receipts.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ReceiptTracker, STATUSES } from '../../src/receipts.js';

const msg = (seq, sender = 'ana') => ({ conversationId: 'c', seq, sender });

describe('ReceiptTracker', () => {
  it('starts at sent for every recipient', () => {
    const r = new ReceiptTracker();
    assert.deepEqual(r.status(msg(1), ['ana', 'bob', 'cara']), {
      seq: 1, status: 'sent', recipients: [{ user: 'bob', status: 'sent' }, { user: 'cara', status: 'sent' }],
    });
    assert.deepEqual(STATUSES, ['sent', 'delivered', 'read']);
  });

  it('one delivered watermark covers every earlier message', () => {
    const r = new ReceiptTracker();
    assert.equal(r.markDelivered('c', 'bob', 5), true);
    for (const seq of [1, 3, 5]) assert.equal(r.status(msg(seq), ['ana', 'bob']).status, 'delivered');
    assert.equal(r.status(msg(6), ['ana', 'bob']).status, 'sent');
  });

  it('read implies delivered', () => {
    const r = new ReceiptTracker();
    r.markRead('c', 'bob', 4);
    assert.deepEqual(r.watermarks('c', 'bob'), { delivered: 4, read: 4 });
  });

  it('never moves a watermark backwards', () => {
    const r = new ReceiptTracker();
    r.markRead('c', 'bob', 7);
    assert.equal(r.markRead('c', 'bob', 3), false);
    assert.equal(r.markDelivered('c', 'bob', 2), false);
    assert.deepEqual(r.watermarks('c', 'bob'), { delivered: 7, read: 7 });
  });

  it('reports the weakest recipient as the overall status', () => {
    const r = new ReceiptTracker();
    r.markRead('c', 'bob', 1);
    r.markDelivered('c', 'cara', 1);
    const s = r.status(msg(1), ['ana', 'bob', 'cara']);
    assert.equal(s.status, 'delivered');
    r.markRead('c', 'cara', 1);
    assert.equal(r.status(msg(1), ['ana', 'bob', 'cara']).status, 'read');
  });

  it('keeps conversations apart and treats a lone sender as sent', () => {
    const r = new ReceiptTracker();
    r.markRead('other', 'bob', 9);
    assert.equal(r.status(msg(1), ['ana', 'bob']).status, 'sent');
    assert.equal(r.status(msg(1), ['ana']).status, 'sent');
    assert.deepEqual(r.watermarks('c', 'nobody'), { delivered: 0, read: 0 });
  });
});
