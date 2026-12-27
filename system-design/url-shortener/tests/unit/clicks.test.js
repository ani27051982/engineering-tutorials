/**
 * Unit tests for the click pipeline: batching, retries with jittered
 * backoff, bounded buffers, at-least-once delivery and dedupe.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ClickAnalytics } from '../../src/analytics.js';
import { ClickBroker, ClickConsumer, ClickProducer, fullJitterBackoff } from '../../src/clicks.js';
import { ManualClock } from '../../src/clock.js';
import { mulberry32 } from '../../src/simulation.js';

function pipeline(options = {}) {
  const clock = new ManualClock(Date.UTC(2026, 2, 1));
  const broker = new ClickBroker();
  const analytics = new ClickAnalytics({ clock });
  const producer = new ClickProducer({ broker, clock, batchSize: 10, flushIntervalMs: 1000, rand: mulberry32(1), ...options });
  const consumer = new ClickConsumer({ broker, analytics });
  return { clock, broker, analytics, producer, consumer };
}

describe('fullJitterBackoff', () => {
  it('stays within [0, min(max, base * 2^attempt))', () => {
    const rand = mulberry32(3);
    for (let attempt = 0; attempt < 12; attempt++) {
      const cap = Math.min(5000, 100 * 2 ** attempt);
      for (let i = 0; i < 50; i++) {
        const d = fullJitterBackoff(attempt, { baseMs: 100, maxMs: 5000, rand });
        assert.ok(d >= 0 && d < cap, `${d} outside [0, ${cap})`);
      }
    }
  });
});

describe('ClickProducer', () => {
  it('sends a batch when it is full and the rest on the timer', () => {
    const { clock, broker, producer } = pipeline();
    for (let i = 0; i < 25; i++) producer.record('abcd');
    assert.equal(broker.log.length, 20);
    producer.tick();
    assert.equal(broker.log.length, 20, 'interval not reached yet');
    clock.advance(1000);
    producer.tick();
    assert.equal(broker.log.length, 25);
  });

  it('keeps events through a broker outage and retries after a jittered backoff', () => {
    const { clock, broker, producer } = pipeline();
    broker.failNext = 2;
    for (let i = 0; i < 10; i++) producer.record('abcd');
    assert.equal(producer.buffer.length, 10);
    assert.equal(producer.flush(), 0, 'still inside the backoff window');
    clock.advance(60_000);
    producer.flush(); // second failure
    clock.advance(60_000);
    producer.flush();
    assert.equal(broker.log.length, 10);
    assert.equal(producer.sendErrors, 2);
  });

  it('drops the oldest events (and counts them) when the buffer is full', () => {
    const { broker, producer } = pipeline({ maxBuffer: 5, batchSize: 100 });
    broker.failNext = 1000;
    for (let i = 0; i < 12; i++) producer.record(`c${i}`);
    assert.equal(producer.buffer.length, 5);
    assert.equal(producer.dropped, 7);
    assert.equal(producer.buffer[0].code, 'c7');
  });

  it('never throws on the redirect path, whatever the broker does', () => {
    const { broker, producer } = pipeline({ batchSize: 1 });
    broker.failNext = 100;
    assert.doesNotThrow(() => producer.record('abcd'));
  });

  it('keeps only the referrer host in events', () => {
    const { producer } = pipeline({ batchSize: 100 });
    producer.record('abcd', { referrer: 'https://news.example/item?token=secret' });
    assert.equal(producer.buffer[0].host, 'news.example');
    assert.ok(!JSON.stringify(producer.buffer[0]).includes('secret'));
  });
});

describe('ClickConsumer (at-least-once + dedupe)', () => {
  it('a lost ack makes the broker hold a batch twice; totals stay exact', () => {
    const { broker, analytics, producer, consumer } = pipeline();
    broker.loseAckNext = 1;
    for (let i = 0; i < 10; i++) producer.record('abcd');
    producer.clock.advance(60_000);
    producer.flush();
    assert.equal(broker.log.length, 20, 'written twice');
    consumer.poll();
    assert.equal(consumer.duplicates, 10);
    assert.equal(analytics.summary('abcd').total, 10);
  });

  it('a trimmed log keeps its offsets, and a consumer that starts late goes on with the oldest event left', () => {
    const { broker, analytics, producer, consumer } = pipeline();
    for (let i = 0; i < 20; i++) producer.record('abcd');
    consumer.poll({ max: 15 });
    broker.trim(consumer.offset);
    broker.trim(3); // already gone: nothing happens
    assert.equal(broker.log.length, 5);
    assert.equal(broker.end(), 20);
    assert.equal(consumer.lag(), 5);
    const late = new ClickConsumer({ broker, analytics: new ClickAnalytics() });
    assert.equal(late.poll(), 5);
    consumer.poll();
    assert.equal(analytics.summary('abcd').total, 20);
  });

  // The consumer object lives on, and with it the ids it has seen: this is a
  // consumer that keeps them in a store next to the counts and the offset.
  it('a consumer crash before committing re-reads events; dedupe skips them', () => {
    const { analytics, producer, consumer } = pipeline();
    for (let i = 0; i < 10; i++) producer.record('abcd');
    consumer.poll({ crashBeforeCommit: true });
    assert.equal(consumer.lag(), 10);
    consumer.poll();
    assert.equal(consumer.lag(), 0);
    assert.equal(analytics.summary('abcd').total, 10);
  });

  it('anomaly without dedupe: the same redelivery double counts', () => {
    const { broker, producer } = pipeline();
    for (let i = 0; i < 10; i++) producer.record('abcd');
    const naive = new ClickAnalytics({ clock: producer.clock });
    const readAll = () => broker.read(0, 100).forEach((e) => naive.record(e.code, { host: e.host, atMs: e.atMs }));
    readAll(); // crash before commit...
    readAll(); // ...and read again
    assert.equal(naive.summary('abcd').total, 20);
  });

  it('counts clicks by event time, not by when they are processed', () => {
    const { clock, analytics, producer, consumer } = pipeline();
    clock.set(Date.UTC(2026, 2, 1, 23, 59, 59));
    for (let i = 0; i < 10; i++) producer.record('abcd');
    clock.set(Date.UTC(2026, 2, 2, 0, 5));
    consumer.poll();
    assert.deepEqual(analytics.summary('abcd').byDay, { '2026-03-01': 10 });
  });
});
