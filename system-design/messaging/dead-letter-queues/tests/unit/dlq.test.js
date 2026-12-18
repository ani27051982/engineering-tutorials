/**
 * The DLQ: the envelope, filters, summary by fingerprint, size and age
 * limits, reopening after a failed replay, and its partitions.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { Broker, partitionFor } from '../../src/broker.js';
import { SimClock } from '../../src/clock.js';
import { DeadLetterQueue, DLQ_TOPIC } from '../../src/dlq.js';
import { DownstreamUnavailableError, SchemaError } from '../../src/errors.js';

const DAY = 86_400_000;

function setup(o = {}) {
  const clock = new SimClock();
  const broker = new Broker({ clock });
  const dlq = new DeadLetterQueue({ broker, clock, partitions: 4, ...o });
  let n = 0;
  const rec = (key, headers = {}) => ({
    topic: 'orders', partition: 2, offset: n++, key, value: { orderId: key, type: 'OrderCreated', items: [{ qty: 1 }] },
    headers: { 'message-id': `msg-${n}`, 'idempotency-key': `msg-${n}`, 'x-request-id': `req-${n}`, 'published-at': 0, schema: 'order-event/v2', ...headers },
  });
  return { clock, broker, dlq, rec };
}

describe('DeadLetterQueue', () => {
  it('writes an envelope with everything needed to debug and replay', () => {
    const { clock, broker, dlq, rec } = setup();
    clock.run(5_000);
    const attempts = [{ at: 1_000, where: 'orders', class: 'DownstreamUnavailableError', message: '503' }, { at: 5_000, where: 'retry.5s', class: 'DownstreamUnavailableError', message: '503' }];
    const r = rec('ord-1', { attempts, 'not-before': 6_000, source: { topic: 'orders', partition: 1, offset: 7 } });
    const e = dlq.add(r, new DownstreamUnavailableError(), attempts);
    assert.equal(e.dlqId, 'dlq-000001');
    assert.equal(e.key, 'ord-1');
    assert.deepEqual(e.source, { topic: 'orders', partition: 1, offset: 7 }, 'the original partition and offset, not the tier\'s');
    assert.deepEqual(e.payload, r.value);
    assert.equal(e.headers['x-request-id'], 'req-1');
    assert.equal(e.headers['not-before'], undefined, 'retry bookkeeping is not part of the headers');
    assert.equal(e.error.kind, 'transient');
    assert.equal(e.error.class, 'DownstreamUnavailableError');
    assert.match(e.error.stackHash, /^[0-9a-f]{8}$/);
    assert.equal(e.firstFailureAt, 1_000);
    assert.equal(e.lastFailureAt, 5_000);
    assert.equal(e.attempts.length, 2);
    assert.equal(e.status, 'open');
    assert.equal(broker.size(DLQ_TOPIC), 1);
    assert.equal(e.dlq.partition, partitionFor('ord-1', 4), 'the DLQ topic is keyed by the order id, like the source');
  });

  it('filters by kind, class, stack hash and key, and groups by fingerprint', () => {
    const { dlq, rec } = setup();
    for (let i = 0; i < 5; i++) dlq.add(rec(`ord-p${i}`), new SchemaError(['items[0].quantity: required integer 1 to 1000']), []);
    for (let i = 0; i < 3; i++) dlq.add(rec(`ord-t${i}`), new DownstreamUnavailableError(), []);
    assert.equal(dlq.list({ kind: 'poison' }).total, 5);
    assert.equal(dlq.list({ errorClass: 'DownstreamUnavailableError' }).total, 3);
    assert.equal(dlq.list({ key: 'ord-p3' }).total, 1);
    const [top, second] = dlq.summary();
    assert.equal(top.count, 5);
    assert.equal(top.class, 'SchemaError');
    assert.equal(second.count, 3);
    assert.equal(dlq.list({ stackHash: top.stackHash }).total, 5);
    assert.equal(dlq.list({}, { limit: 2 }).entries.length, 2);
  });

  it('a size limit evicts the oldest open entries (and counts them)', () => {
    const { dlq, rec } = setup({ maxEntries: 3 });
    for (let i = 0; i < 5; i++) dlq.add(rec(`ord-${i}`), new SchemaError(['x']), []);
    assert.equal(dlq.depth, 3);
    assert.equal(dlq.stats.evicted, 2);
    assert.equal(dlq.get('dlq-000001').status, 'evicted');
    assert.equal(dlq.list({}).entries[0].dlqId, 'dlq-000003');
  });

  it('retention expires entries older than maxAgeMs; oldest age is reported', () => {
    const { clock, dlq, rec } = setup({ maxAgeMs: 14 * DAY });
    dlq.add(rec('ord-1'), new SchemaError(['x']), []);
    clock.run(10 * DAY);
    dlq.add(rec('ord-2'), new SchemaError(['x']), []);
    assert.equal(dlq.oldestAgeMs(), 10 * DAY);
    clock.run(15 * DAY);
    assert.equal(dlq.expire(), 1);
    assert.equal(dlq.depth, 1);
    assert.equal(dlq.oldestAgeMs(), 5 * DAY);
  });

  it('a replay that fails again reopens its entry instead of making a new one', () => {
    const { dlq, rec } = setup();
    const e = dlq.add(rec('ord-1'), new SchemaError(['x']), []);
    dlq.markReplaying(e.dlqId, 'job-1');
    assert.equal(dlq.depth, 0);
    const again = dlq.add(rec('ord-1', { 'redrive-of': e.dlqId }), new DownstreamUnavailableError(), [{ at: 0 }]);
    assert.equal(again, e);
    assert.equal(e.status, 'open');
    assert.equal(e.redrives, 1);
    assert.equal(e.error.kind, 'transient');
    assert.equal(dlq.stats.added, 1);
    assert.equal(dlq.stats.reopened, 1);
  });

  it('marks replayed and discarded entries closed', () => {
    const { dlq, rec } = setup();
    const a = dlq.add(rec('ord-1'), new SchemaError(['x']), []);
    const b = dlq.add(rec('ord-2'), new SchemaError(['x']), []);
    dlq.markReplaying(a.dlqId, 'job-1');
    dlq.markReplayed(a.dlqId);
    assert.equal(a.status, 'replayed');
    assert.equal(dlq.discard(b.dlqId).status, 'discarded');
    assert.equal(dlq.discard(b.dlqId), undefined, 'twice does nothing');
    assert.equal(dlq.depth, 0);
    assert.equal(DeadLetterQueue.matcher({ status: 'any' })(a), true);
  });
});
