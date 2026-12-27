/**
 * One member of a consumer group: the loop every service runs.
 *
 *   fetch a batch from the owned partitions
 *   -> spend the processing time (simulated cost, 0 on the real server)
 *   -> run the handler on each record (side effects, publishes)
 *   -> commit the offsets of what was handled
 *   -> fetch again, or sleep until the bus says a partition has news
 *
 * Delivery is at-least-once: effects happen before the commit, so a crash
 * between the two, or a rebalance that fences the commit, makes the same
 * records arrive again. Handlers are therefore idempotent.
 *
 * Errors:
 * - `TransientError` (a dependency is down): the partition stops at that
 *   record and retries it after a jittered exponential backoff, forever.
 *   Skipping would break per-key order; waiting is the price. The member
 *   fetches nothing else while it backs off, so its other partitions wait
 *   too (a Kafka client can pause just the failing partition).
 * - any other error (a poison event: a bad payload, a bug): the record is
 *   tried `maxAttempts` times, then published to `<topic>.dlq` with the
 *   error, committed, and the partition moves on. Without a DLQ one bad
 *   record blocks its partition for ever.
 * @module consumer
 *
 * @author Animesh Kumar Dubey
 */

import { tpKey } from './bus.js';
import { silentLogger } from './log.js';

/** A failure that will go away (dependency down, timeout): retry, keep the order. */
export class TransientError extends Error {}

/**
 * Exponential backoff with "equal jitter": half of the step is fixed, half
 * random, so retries from many consumers spread out instead of arriving in
 * waves, and never come back sooner than half the step.
 * @param {number} attempt 1 for the first retry
 * @param {{baseMs: number, capMs: number}} o
 * @param {() => number} rand
 */
export function backoffMs(attempt, { baseMs, capMs }, rand) {
  const step = Math.min(capMs, baseMs * 2 ** (attempt - 1));
  return step / 2 + rand() * (step / 2);
}

export class ConsumerInstance {
  /**
   * @param {object} o
   * @param {import('./bus.js').EventBus} o.bus
   * @param {import('./bus.js').ConsumerGroup} o.group
   * @param {string} o.id member id
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {(event: object, record: object) => void} o.handle may throw
   * @param {(event: object) => number} [o.costOf] simulated ms per record
   * @param {number} [o.maxBatch]
   * @param {number} [o.fetchWaitMs] delay between "data arrived" and the fetch (batching)
   * @param {number} [o.batchOverheadMs] fetch plus commit round trips per batch
   * @param {{baseMs: number, capMs: number, maxAttempts: number}} [o.retry]
   * @param {boolean} [o.dlq] dead-letter after maxAttempts (false: retry for ever)
   * @param {number} [o.sessionTimeoutMs] how long a dead member keeps its partitions
   * @param {() => number} [o.rand]
   * @param {object} [o.logger]
   */
  constructor({
    bus, group, id, clock, handle, costOf = () => 0, maxBatch = 100, fetchWaitMs = 0, batchOverheadMs = 0,
    retry = { baseMs: 10, capMs: 1000, maxAttempts: 3 }, dlq = true, sessionTimeoutMs = 3000, rand = Math.random, logger = silentLogger,
  }) {
    Object.assign(this, { bus, group, id, clock, handle, costOf, maxBatch, fetchWaitMs, batchOverheadMs, retry, dlq, sessionTimeoutMs, rand, logger });
    this.running = false;
    this.paused = false;
    this.busy = false;
    this.scheduled = null;
    this.inflight = null;
    this.crashAfterEffects = false;
    this.slowFactor = 1;
    this.attempts = new Map();
    this.generation = 0;
    this.stats = { batches: 0, handled: 0, retries: 0, deadLettered: 0, crashes: 0, busyMs: 0 };
  }

  /** Joins the group and starts fetching. */
  start() {
    this.running = true;
    this.group.runners.set(this.id, this);
    this.generation = this.group.join(this.id);
    this.wake();
    return this;
  }

  /** Leaves the group cleanly (graceful shutdown: partitions move at once). */
  stop() {
    this.running = false;
    this.clock.cancel(this.scheduled);
    this.clock.cancel(this.inflight);
    this.scheduled = this.inflight = null;
    this.busy = false;
    this.group.leave(this.id);
    this.group.runners.delete(this.id);
  }

  /** The group was rebalanced: positions moved, maybe new partitions. */
  onRebalance(generation) {
    this.generation = generation;
    this.wake();
  }

  /** Called when an owned partition has a new record. */
  wake() {
    if (!this.running || this.paused || this.busy || this.scheduled) return;
    this.scheduled = this.clock.after(this.fetchWaitMs, () => {
      this.scheduled = null;
      this.tick();
    });
  }

  /** Stops fetching but stays in the group (partitions stay owned: lag grows). */
  pause() {
    this.paused = true;
  }

  resume() {
    this.paused = false;
    this.wake();
  }

  /**
   * The process dies. With `afterEffects`, it dies after its current (or
   * next) batch ran its effects but before the commit: those records will
   * be delivered again. The group notices after the session timeout.
   */
  crash({ afterEffects = false } = {}) {
    if (afterEffects && this.running) {
      this.crashAfterEffects = true;
      if (!this.busy) this.wake();
      return;
    }
    this.#die();
  }

  #die() {
    this.stats.crashes++;
    this.running = false;
    this.crashAfterEffects = false;
    this.clock.cancel(this.scheduled);
    this.clock.cancel(this.inflight);
    this.scheduled = this.inflight = null;
    this.busy = false;
    this.group.runners.delete(this.id);
    // The group only finds out when heartbeats stop for sessionTimeoutMs.
    this.clock.after(this.sessionTimeoutMs, () => {
      if (!this.running) this.group.leave(this.id);
    });
  }

  /** A crashed member starts again (a new process with the same id). */
  restart() {
    if (this.running) return;
    this.group.members.delete(this.id);
    this.attempts.clear();
    this.start();
  }

  tick() {
    if (!this.running || this.paused || this.busy) return;
    const records = this.group.poll(this.id, this.maxBatch);
    if (records.length === 0) return; // idle until the bus wakes us
    this.busy = true;
    let cost = this.batchOverheadMs;
    for (const r of records) cost += this.costOf(r.event);
    cost *= this.slowFactor;
    this.stats.busyMs += cost;
    const gen = this.generation;
    this.inflight = this.clock.after(cost, () => this.#complete(records, gen));
  }

  #complete(records, gen) {
    this.inflight = null;
    this.busy = false;
    if (!this.running) return;
    this.stats.batches++;
    const commits = new Map();
    let retryAfter = -1;
    const stoppedAt = new Map(); // tpKey -> first offset not handled
    for (const r of records) {
      const key = tpKey(r.topic, r.partition);
      if (stoppedAt.has(key)) continue; // keep per-partition order: nothing after a failure
      try {
        this.handle(r.event, r);
        this.stats.handled++;
        commits.set(key, r.offset + 1);
        if (this.attempts.size) this.attempts.delete(`${key}@${r.offset}`);
      } catch (err) {
        const aKey = `${key}@${r.offset}`;
        const attempt = (this.attempts.get(aKey) ?? 0) + 1;
        this.attempts.set(aKey, attempt);
        if (!(err instanceof TransientError) && this.dlq && attempt >= this.retry.maxAttempts) {
          this.#deadLetter(r, err, attempt);
          this.attempts.delete(aKey);
          commits.set(key, r.offset + 1);
          continue;
        }
        this.stats.retries++;
        stoppedAt.set(key, r.offset);
        retryAfter = Math.max(retryAfter, backoffMs(attempt, this.retry, this.rand));
        if (this.logger.enabled) {
          this.logger.warn('event failed', { service: this.group.name, eventId: r.event.id, type: r.event.type, correlationId: r.event.correlationId, attempt, transient: err instanceof TransientError, error: err.message });
        }
      }
    }
    for (const [key, offset] of stoppedAt) this.group.rewind(this.id, key, offset);
    if (this.crashAfterEffects) {
      this.#die(); // effects are done, the commit never happens
      return;
    }
    if (commits.size) this.group.commit(this.id, gen, commits);
    if (retryAfter >= 0) {
      this.busy = true; // nothing else is fetched while we back off
      this.inflight = this.clock.after(retryAfter, () => {
        this.inflight = null;
        this.busy = false;
        this.tick();
      });
    } else if (this.group.hasData(this.id)) this.tick();
  }

  #deadLetter(r, err, attempts) {
    this.stats.deadLettered++;
    const topic = `${r.topic}.dlq`;
    this.bus.createTopic(topic, 1);
    this.bus.publish(topic, r.key, {
      id: `dlq-${r.event.id}-${this.group.name}`, type: 'DeadLetter', key: r.key, correlationId: r.event.correlationId, causationId: r.event.id,
      producer: this.group.name, orderVersion: r.event.orderVersion,
      data: { group: this.group.name, topic: r.topic, partition: r.partition, offset: r.offset, attempts, error: err.message, event: r.event },
    }, { bytes: 0 });
    if (this.logger.enabled) {
      this.logger.error('event dead-lettered', { service: this.group.name, eventId: r.event.id, type: r.event.type, correlationId: r.event.correlationId, causationId: r.event.causationId, topic: r.topic, partition: r.partition, offset: r.offset, attempts, error: err.message });
    }
  }
}
