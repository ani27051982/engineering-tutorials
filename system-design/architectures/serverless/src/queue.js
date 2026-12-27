/**
 * A message queue split into partitions (shards), and the poller that
 * turns it into function invocations (an "event source mapping").
 *
 * Routing: a message's key picks its partition, `hash(key) % partitions`.
 * Inside a partition, an ordered queue can split work into
 * `lanesPerPartition` lanes by a second hash of the key (the idea of a
 * "parallelization factor" on a stream shard): more lanes means more
 * concurrent batches, and one key still always lands in one lane, so its
 * order is kept.
 *
 * Two delivery modes:
 * - **unordered** (a standard queue): any poller takes any visible
 *   message; many batches of one key can run at once, so a later message
 *   can finish before an earlier one. A received message is invisible for
 *   `visibilityTimeoutMs`; if it is not deleted by then it becomes visible
 *   again and is delivered again, even if the first consumer is still
 *   working on it. After `maxReceives` deliveries it goes to the DLQ.
 * - **ordered** (a FIFO queue or a stream): one batch per lane at a time,
 *   always from the head. A failed batch keeps its lane blocked and is
 *   retried (head-of-line blocking); the head message goes to the DLQ
 *   after `maxReceives` failed attempts so the lane can move on.
 *
 * Both are at least once: a crash, a timeout or a visibility timeout
 * shorter than the function's duration all mean redelivery.
 *
 * Scaling the consumers: in ordered mode each lane is owned by one
 * consumer (one concurrent invocation); `assignLanes` maps lanes to
 * consumers, and changing the consumer count rebalances. The `sticky`
 * strategy moves only the lanes it must; `modulo` reshuffles most of them.
 * @module queue
 *
 * @author Animesh Kumar Dubey
 */

import { DeadLetterQueue, backoffMs } from './async.js';
import { hashKey, mulberry32 } from './clock.js';
import { OUTCOME } from './platform.js';

/** @param {string} key @param {number} partitions */
export const partitionFor = (key, partitions) => hashKey(key) % partitions;
/** @param {string} key @param {number} lanes */
export const laneFor = (key, lanes) => (lanes === 1 ? 0 : hashKey(`lane:${key}`) % lanes);

/**
 * Maps lanes to consumers.
 * @param {number} laneCount
 * @param {number} consumers
 * @param {'sticky'|'modulo'} [strategy]
 * @param {number[]|null} [previous] the previous owner of each lane
 * @returns {{owner: number[], moved: number, counts: number[]}}
 */
export function assignLanes(laneCount, consumers, strategy = 'sticky', previous = null) {
  const n = Math.max(1, consumers);
  const owner = new Array(laneCount);
  if (strategy === 'modulo' || !previous) {
    for (let l = 0; l < laneCount; l++) owner[l] = l % n;
  } else {
    // Every consumer ends with floor(L/n) or ceil(L/n) lanes. Owners keep what they can within
    // that: first up to the floor, then (L mod n) of them one more. Only the rest moves.
    const base = Math.floor(laneCount / n);
    let extra = laneCount % n;
    const counts = new Array(n).fill(0);
    const over = [];
    const orphans = [];
    for (let l = 0; l < laneCount; l++) {
      const p = previous[l];
      if (p !== undefined && p < n && counts[p] < base) {
        owner[l] = p;
        counts[p]++;
      } else if (p !== undefined && p < n) over.push(l);
      else orphans.push(l);
    }
    for (const l of over) {
      const p = previous[l];
      if (extra > 0 && counts[p] === base) {
        owner[l] = p;
        counts[p]++;
        extra--;
      } else orphans.push(l);
    }
    for (const l of orphans) {
      let best = 0;
      for (let c = 1; c < n; c++) if (counts[c] < counts[best]) best = c;
      owner[l] = best;
      counts[best]++;
    }
  }
  const counts = new Array(n).fill(0);
  let moved = 0;
  for (let l = 0; l < laneCount; l++) {
    counts[owner[l]]++;
    if (previous && previous[l] !== owner[l]) moved++;
  }
  return { owner, moved, counts };
}

/** A partitioned queue. */
export class MessageQueue {
  /**
   * @param {object} o
   * @param {string} o.name
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {number} [o.partitions]
   * @param {boolean} [o.ordered]
   * @param {number} [o.lanesPerPartition] ordered mode only
   * @param {number} [o.visibilityTimeoutMs]
   * @param {number} [o.maxReceives] deliveries (unordered) or failed attempts of the head (ordered) before the DLQ
   * @param {number} [o.maxAgeMs] older messages go to the DLQ instead of being delivered
   */
  constructor({ name, clock, partitions = 1, ordered = false, lanesPerPartition = 1, visibilityTimeoutMs = 30_000, maxReceives = 3, maxAgeMs = Infinity, dlq = null }) {
    Object.assign(this, { name, clock, partitions, ordered, lanesPerPartition: ordered ? lanesPerPartition : 1, visibilityTimeoutMs, maxReceives, maxAgeMs });
    this.dlq = dlq ?? new DeadLetterQueue(`${name}.dlq`);
    this.laneCount = partitions * this.lanesPerPartition;
    this.lanes = Array.from({ length: this.laneCount }, () => ({ q: [], head: 0, busy: false, token: 0, timer: null }));
    this.ready = [];
    this.readyHead = 0;
    this.live = new Set(); // unordered mode: every message not yet deleted, oldest first
    this.keySeq = new Map();
    this.listeners = [];
    this.nextId = 1;
    this.inflight = 0;
    this.stats = { sent: 0, deliveries: 0, redeliveries: 0, deleted: 0, deadLettered: 0, visibilityExpired: 0, lastDeleteAt: 0, perPartition: new Array(partitions).fill(0), perLane: new Array(this.laneCount).fill(0) };
    this.ages = [];
    this.timers = new Set();
  }

  /** Cancels every pending timer (shutdown). */
  stop() {
    for (const t of this.timers) this.clock.cancel(t);
    this.timers.clear();
  }

  #later(ms, fn) {
    const t = this.clock.after(ms, () => {
      this.timers.delete(t);
      fn();
    });
    this.timers.add(t);
    return t;
  }

  /** @param {() => void} fn called when messages may have become available */
  onReady(fn) {
    this.listeners.push(fn);
  }

  #notify() {
    for (const fn of this.listeners) fn();
  }

  /**
   * Sends a message.
   * @param {string} key the partition key (and the ordering key)
   * @param {object} body
   * @returns {object} the message (id, partition, lane, seq)
   */
  send(key, body) {
    const seq = (this.keySeq.get(key) ?? 0) + 1;
    this.keySeq.set(key, seq);
    const partition = partitionFor(key, this.partitions);
    const lane = partition * this.lanesPerPartition + laneFor(key, this.lanesPerPartition);
    const msg = { id: `${this.name}-${this.nextId++}`, key, body, seq, partition, lane, sentAt: this.clock.now(), receives: 0, failures: 0, state: 'ready', token: 0 };
    this.stats.sent++;
    this.stats.perPartition[partition]++;
    this.stats.perLane[lane]++;
    if (this.ordered) this.lanes[lane].q.push(msg);
    else {
      this.ready.push(msg);
      this.live.add(msg);
    }
    this.#notify();
    return msg;
  }

  /** @param {number} lane @returns {boolean} an ordered lane has a batch to give */
  canReceive(lane) {
    const L = this.lanes[lane];
    return !L.busy && L.head < L.q.length;
  }

  /**
   * Receives up to `max` messages: from any partition (unordered), or from
   * the head of one lane (ordered).
   * @param {number} max
   * @param {number} [lane] required in ordered mode
   * @returns {object[]} the batch (empty if nothing is available)
   */
  receive(max, lane = 0) {
    const now = this.clock.now();
    const batch = [];
    if (this.ordered) {
      const L = this.lanes[lane];
      if (L.busy) return batch;
      while (L.head < L.q.length && (L.q[L.head].state === 'done' || L.q[L.head].state === 'dead')) L.head++;
      while (L.head + batch.length < L.q.length && batch.length < max) {
        const m = L.q[L.head + batch.length];
        if (m.state !== 'ready') break;
        if (now - m.sentAt > this.maxAgeMs && batch.length === 0) {
          L.head++;
          this.#deadLetter(m, 'MaxAgeExceeded');
          continue;
        }
        batch.push(m);
      }
      if (batch.length === 0) return batch;
      L.busy = true;
      L.token++;
      const token = L.token;
      batch.laneToken = token;
      L.timer = this.#later(this.visibilityTimeoutMs, () => {
        if (L.token !== token || !L.busy) return;
        // Still running past the visibility timeout: the lane opens and the batch will be delivered again.
        this.stats.visibilityExpired += batch.filter((m) => m.state === 'inflight').length;
        L.busy = false;
        for (const m of batch) if (m.state === 'inflight') m.state = 'ready';
        this.#notify();
      });
    } else {
      while (this.readyHead < this.ready.length && batch.length < max) {
        const m = this.ready[this.readyHead++];
        if (m.state !== 'ready') continue;
        if (now - m.sentAt > this.maxAgeMs) {
          this.#deadLetter(m, 'MaxAgeExceeded');
          continue;
        }
        batch.push(m);
      }
      if (this.readyHead > 4096 && this.readyHead > this.ready.length / 2) {
        this.ready = this.ready.slice(this.readyHead);
        this.readyHead = 0;
      }
      if (batch.length === 0) return batch;
      const tokens = batch.map((m) => m.token + 1);
      this.#later(this.visibilityTimeoutMs, () => {
        let back = 0;
        batch.forEach((m, i) => {
          if (m.state !== 'inflight' || m.token !== tokens[i]) return;
          this.stats.visibilityExpired++;
          this.inflight--;
          this.#reappear(m);
          back++;
        });
        if (back) this.#notify();
      });
    }
    for (const m of batch) {
      if (m.state !== 'inflight' && !this.ordered) this.inflight++;
      m.state = 'inflight';
      m.token++;
      m.receives++;
      this.stats.deliveries++;
      if (m.receives > 1) this.stats.redeliveries++;
    }
    return batch;
  }

  /**
   * Finishes a batch: deletes what succeeded, retries what failed.
   * @param {object[]} batch
   * @param {{failed?: Set<string>|'all', retryDelayMs?: number|null}} [o] ids that failed;
   *   `retryDelayMs` makes failed messages visible after that delay (default: when the visibility timeout ends)
   */
  complete(batch, { failed = new Set(), retryDelayMs = null } = {}) {
    const isFailed = (m) => failed === 'all' || failed.has(m.id);
    const now = this.clock.now();
    if (this.ordered) {
      const L = this.lanes[batch[0].lane];
      // A batch whose visibility timeout ran out no longer owns its lane: another delivery may be running.
      const owns = L.busy && L.token === batch.laneToken;
      // Delete the successful prefix only: a message after a failure is retried with it, to keep order.
      let firstFailure = -1;
      for (let i = 0; i < batch.length; i++) {
        if (isFailed(batch[i])) {
          firstFailure = i;
          break;
        }
        this.#delete(batch[i], now);
      }
      while (L.head < L.q.length && L.q[L.head].state === 'done') L.head++;
      if (L.head > 1024 && L.head > L.q.length / 2) {
        L.q = L.q.slice(L.head);
        L.head = 0;
      }
      if (!owns) {
        this.#notify();
        return;
      }
      if (firstFailure >= 0) {
        const head = batch[firstFailure];
        for (let i = firstFailure; i < batch.length; i++) if (batch[i].state === 'inflight') batch[i].state = 'ready';
        head.failures++;
        if (head.state !== 'done' && head.failures >= this.maxReceives && L.q[L.head] === head) {
          L.head++;
          this.#deadLetter(head, 'MaxReceivesExceeded');
        }
      }
      this.clock.cancel(L.timer);
      this.timers.delete(L.timer);
      L.token++;
      if (firstFailure >= 0 && retryDelayMs) {
        const token = L.token;
        L.timer = this.#later(retryDelayMs, () => {
          if (L.token !== token) return;
          L.busy = false;
          this.#notify();
        });
      } else L.busy = false;
      this.#notify();
      return;
    }
    let back = 0;
    for (const m of batch) {
      if (!isFailed(m)) {
        this.#delete(m, now);
        continue;
      }
      if (m.state !== 'inflight' || retryDelayMs === null) continue; // reappears when its visibility timeout ends
      m.token++; // the batch's visibility timer no longer applies to it
      const token = m.token;
      this.#later(retryDelayMs, () => {
        if (m.state !== 'inflight' || m.token !== token) return;
        this.inflight--;
        this.#reappear(m);
        this.#notify();
      });
      back++;
    }
    if (back === 0) this.#notify();
  }

  #reappear(m) {
    if (m.receives >= this.maxReceives) return this.#deadLetter(m, 'MaxReceivesExceeded');
    m.state = 'ready';
    this.ready.push(m);
  }

  #delete(m, now) {
    if (m.state === 'done' || m.state === 'dead') return;
    if (m.state === 'inflight' && !this.ordered) this.inflight--;
    m.state = 'done';
    this.live.delete(m);
    this.stats.deleted++;
    this.stats.lastDeleteAt = now;
    this.ages.push(now - m.sentAt);
  }

  #deadLetter(m, reason) {
    if (m.state === 'inflight' && !this.ordered) this.inflight--;
    m.state = 'dead';
    this.live.delete(m);
    this.stats.deadLettered++;
    this.dlq.add({ id: m.id, key: m.key, seq: m.seq, body: m.body, receives: m.receives, failures: m.failures, ageMs: this.clock.now() - m.sentAt }, reason);
  }

  /** @returns {number} messages not yet deleted or dead-lettered */
  get depth() {
    return this.stats.sent - this.stats.deleted - this.stats.deadLettered;
  }

  /**
   * Counts a message until it is deleted or dead-lettered, wherever it is:
   * ready, in flight or waiting for a retry. Looking only at the ready ones
   * would show 0 for a queue that does nothing but fail and retry.
   * @returns {number} age in ms of the oldest message not yet deleted (0 if none)
   */
  oldestAgeMs() {
    const now = this.clock.now();
    let oldest = Infinity;
    if (this.ordered) {
      for (const L of this.lanes) {
        for (let i = L.head; i < L.q.length; i++) {
          if (L.q[i].state === 'done' || L.q[i].state === 'dead') continue;
          oldest = Math.min(oldest, L.q[i].sentAt);
          break;
        }
      }
    } else {
      // A Set keeps the order of sending, so the first one left is the oldest.
      for (const m of this.live) {
        oldest = m.sentAt;
        break;
      }
    }
    return oldest === Infinity ? 0 : now - oldest;
  }

  /** Messages waiting per lane (ordered) or per partition (unordered), for skew. */
  backlogByLane() {
    if (!this.ordered) return [this.depth];
    return this.lanes.map((L) => {
      let n = 0;
      for (let i = L.head; i < L.q.length; i++) if (L.q[i].state !== 'done' && L.q[i].state !== 'dead') n++;
      return n;
    });
  }
}

/** Polls a queue and invokes a function with batches of records. */
export class EventSourceMapping {
  /**
   * @param {object} o
   * @param {MessageQueue} o.queue
   * @param {import('./platform.js').Platform} o.platform
   * @param {string} o.functionName
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {number} [o.batchSize]
   * @param {number} [o.maxConcurrency] concurrent batches (consumers)
   * @param {'sticky'|'modulo'} [o.assignment] ordered mode: how lanes move when consumers change
   * @param {number|null} [o.retryDelayMs] failed records come back after this (default: the visibility timeout)
   * @param {{baseMs: number, capMs: number}} [o.throttleBackoff]
   */
  constructor({ queue, platform, functionName, clock, rand = mulberry32(5), batchSize = 10, maxConcurrency = 5, assignment = 'sticky', retryDelayMs = null, throttleBackoff = { baseMs: 100, capMs: 5000 } }) {
    Object.assign(this, { queue, platform, functionName, clock, rand, batchSize, assignment, retryDelayMs, throttleBackoff });
    this.maxConcurrency = maxConcurrency;
    this.inFlight = 0;
    this.running = false;
    this.pumping = false;
    this.again = false;
    this.throttleStreak = 0;
    this.stats = { batches: 0, records: 0, ok: 0, failedBatches: 0, failedRecords: 0, throttled: 0, rebalances: 0, lanesMoved: 0 };
    this.consumers = [];
    this.owner = null;
    if (queue.ordered) this.#assign(maxConcurrency);
    queue.onReady(() => this.pump());
  }

  /** Starts polling. */
  start() {
    this.running = true;
    this.pump();
    return this;
  }

  stop() {
    this.running = false;
  }

  /**
   * Changes the number of concurrent consumers. In ordered mode the lanes are
   * reassigned; a lane in flight finishes on its old owner first.
   * @param {number} n
   * @returns {{moved: number, counts: number[]}}
   */
  setConcurrency(n) {
    this.maxConcurrency = n;
    let r = { moved: 0, counts: [] };
    if (this.queue.ordered) r = this.#assign(n);
    this.pump();
    return r;
  }

  /** @returns {{lane: number, consumer: number}[]} */
  mapping() {
    return this.owner ? this.owner.map((consumer, lane) => ({ lane, consumer })) : [];
  }

  #assign(n) {
    const consumers = Math.min(n, this.queue.laneCount);
    const r = assignLanes(this.queue.laneCount, consumers, this.assignment, this.owner);
    if (this.owner) {
      this.stats.rebalances++;
      this.stats.lanesMoved += r.moved;
    }
    this.owner = r.owner;
    // Consumer objects are kept (an in-flight batch clears its consumer's busy flag when it ends).
    const old = this.consumers;
    this.consumers = Array.from({ length: consumers }, (_, c) => {
      const k = old[c] ?? { id: c, busy: false, lanes: [], next: 0 };
      k.lanes = [];
      k.next = 0;
      return k;
    });
    r.owner.forEach((c, lane) => this.consumers[c].lanes.push(lane));
    return { moved: r.moved, counts: r.counts };
  }

  /** Starts as many batches as the concurrency allows. */
  pump() {
    if (!this.running) return;
    if (this.pumping) {
      this.again = true;
      return;
    }
    this.pumping = true;
    do {
      this.again = false;
      if (this.queue.ordered) {
        for (const c of this.consumers) {
          if (c.busy || c.id >= this.maxConcurrency) continue;
          for (let k = 0; k < c.lanes.length; k++) {
            const lane = c.lanes[(c.next + k) % c.lanes.length];
            if (!this.queue.canReceive(lane)) continue;
            const batch = this.queue.receive(this.batchSize, lane);
            if (batch.length === 0) continue;
            c.next = (c.next + k + 1) % c.lanes.length;
            this.#launch(batch, c);
            break;
          }
        }
      } else {
        while (this.inFlight < this.maxConcurrency) {
          const batch = this.queue.receive(this.batchSize);
          if (batch.length === 0) break;
          this.#launch(batch, null);
        }
      }
    } while (this.again);
    this.pumping = false;
  }

  #launch(batch, consumer) {
    this.inFlight++;
    if (consumer) consumer.busy = true;
    this.stats.batches++;
    this.stats.records += batch.length;
    const event = {
      Records: batch.map((m) => ({ messageId: m.id, key: m.key, seq: m.seq, body: m.body, receiveCount: m.receives, partition: m.partition, lane: m.lane, sentAt: m.sentAt })),
    };
    this.platform.invoke(this.functionName, event, { source: 'queue' }, (r) => {
      this.inFlight--;
      if (consumer) consumer.busy = false;
      if (r.outcome === OUTCOME.OK) {
        this.throttleStreak = 0;
        const failures = new Set((r.value?.batchItemFailures ?? []).map((f) => f.itemIdentifier));
        if (failures.size) {
          this.stats.failedBatches++;
          this.stats.failedRecords += failures.size;
        } else this.stats.ok++;
        this.queue.complete(batch, { failed: failures, retryDelayMs: this.retryDelayMs });
      } else if (r.outcome === OUTCOME.THROTTLED) {
        this.stats.throttled++;
        this.throttleStreak++;
        this.queue.complete(batch, { failed: 'all', retryDelayMs: backoffMs(this.throttleStreak, this.throttleBackoff, this.rand) });
      } else {
        this.stats.failedBatches++;
        this.stats.failedRecords += batch.length;
        this.queue.complete(batch, { failed: 'all', retryDelayMs: this.retryDelayMs });
      }
      this.pump();
    });
  }
}
