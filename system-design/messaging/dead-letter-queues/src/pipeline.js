/**
 * The order-processing pipeline: a producer, the `orders` topic, the
 * processor (one worker per partition), retry tiers, the parking lot, the
 * DLQ, the rejected topic, redrive consumers and two breakers.
 *
 * Two strategies, chosen with `strategy`:
 *
 * - `in-place`: retry the failed record where it stands, with exponential
 *   backoff and jitter, up to `maxAttempts`, then dead-letter it. Order is
 *   kept, but the partition is blocked while the head retries (head-of-line
 *   blocking): one bad warehouse stalls every order behind it.
 * - `retry-topics` (the production design): classify the failure and move
 *   the record out of the way at once.
 *
 *     poison     -> DLQ now
 *     transient  -> orders.retry.5s -> orders.retry.1m -> orders.retry.10m -> DLQ
 *     semantic   -> orders.rejected (a business outcome; no retry)
 *     unknown    -> DLQ now (a bug in our code does not fix itself)
 *
 *   Moving a record out breaks per-key order unless later records of the
 *   same key wait too. With `parking` on, the key is held (in a hold table
 *   that is kept outside the consumers, so it survives a crash of one): later
 *   records of a held key go to the parking lot, and are released in order
 *   when the head succeeds (from a tier, or from a redrive). If the head is
 *   dead-lettered the key stays held (`onDeadLetter: 'hold'`, strict order)
 *   or its parked records are let go (`'release'`, availability first).
 *
 * The hold table and the parking lot are one Map in this object. It stands in
 * for what production needs: a table that any instance can read, or a
 * compacted topic for the holds and an ordinary one for the parked records
 * (compaction keeps only the last record of a key). Here it survives
 * `crashMember`, but not the end of the process.
 *
 * The storm breaker pauses consumption when the DLQ rate of failures that a
 * pause can fix rises far above its baseline (a bad deploy); the downstream
 * breaker pauses it when most calls fail (a full outage). Paused messages
 * wait in the log, not in the DLQ.
 * @module pipeline
 *
 * Author: Animesh Kumar Dubey
 */

import { backoffMs } from './backoff.js';
import { Breaker, RateMonitor } from './breaker.js';
import { Broker, ConsumerGroup, hashKey } from './broker.js';
import { mulberry32 } from './clock.js';
import { PartitionWorker } from './consumer.js';
import { DeadLetterQueue } from './dlq.js';
import { Downstream } from './downstream.js';
import { classify, errorClass, SchemaError, TimeoutError } from './errors.js';
import { silentLogger } from './log.js';
import { SCHEMA, validateOrderEvent } from './messages.js';

export const MAIN = 'orders';
export const REJECTED = 'orders.rejected';
export const REDRIVE = 'orders.redrive';
export const DEFAULT_TIERS = Object.freeze([
  Object.freeze({ name: '5s', delayMs: 5_000 }),
  Object.freeze({ name: '1m', delayMs: 60_000 }),
  Object.freeze({ name: '10m', delayMs: 600_000 }),
]);
export const tierTopic = (tier) => `orders.retry.${tier.name}`;

/** Kinds of dead letter a pause can fix (the storm breaker counts only these). */
export const PAUSABLE = Object.freeze(['unknown', 'transient']);

/**
 * A deliberate bug, switched on to play a bad deploy: the new code reads
 * a field that some events do not have. It throws a real TypeError.
 */
function enrichForLabel(event) {
  return event.shipping.address.line1.toUpperCase();
}

export class Pipeline {
  /**
   * @param {object} o
   * @param {object} o.clock
   * @param {() => number} [o.rand]
   * @param {object} [o.logger]
   * @param {number} [o.partitions]
   * @param {'retry-topics'|'in-place'} [o.strategy]
   * @param {boolean} [o.classifyErrors] false: every error is retried the same way (the naive consumer)
   * @param {boolean} [o.parking]
   * @param {{name: string, delayMs: number}[]} [o.tiers]
   * @param {{maxAttempts: number, baseMs: number, capMs: number, jitter: string}} [o.inPlace]
   * @param {number} [o.timeoutMs] per downstream call
   * @param {Downstream} [o.downstream] or o.downstreamOptions
   * @param {object} [o.downstreamOptions]
   * @param {object} [o.dlq] DeadLetterQueue options (partitions, maxEntries, maxAgeMs)
   * @param {'hold'|'release'} [o.onDeadLetter]
   * @param {object|null} [o.storm] storm alert and breaker options, or null
   * @param {object|null} [o.downstreamBreaker] options, or null
   * @param {number} [o.members] instances in the main consumer group
   * @param {boolean} [o.durableHolds] true: the hold table and the parking lot outlive a consumer (as if
   *   they were in the broker or in a database); false: they are in the memory of the member that owns the partition,
   *   and `crashMember` loses them
   * @param {(rec: object, outcome: string, kind: string|null, where: string, err: Error|null) => void} [o.onTerminal]
   * @param {(rec: object, ms: number) => void} [o.onCall] after every downstream call, with its duration
   */
  constructor({
    clock, rand = mulberry32(1), logger = silentLogger, partitions = 8, strategy = 'retry-topics', classifyErrors = true, parking = true,
    tiers = DEFAULT_TIERS, inPlace = { maxAttempts: 4, baseMs: 200, capMs: 5_000, jitter: 'full' }, timeoutMs = 1_000,
    downstream = null, downstreamOptions = {}, dlq = {}, onDeadLetter = 'hold', storm = null, downstreamBreaker = null, members = 1, durableHolds = true,
    consumer = { name: 'order-processor', version: 'v1' }, onTerminal = () => {}, onCall = () => {},
  }) {
    if (strategy !== 'retry-topics' && strategy !== 'in-place') throw new RangeError(`unknown strategy ${strategy}`);
    Object.assign(this, { clock, rand, logger, partitions, strategy, classifyErrors, parking: parking && strategy === 'retry-topics', tiers, inPlace, timeoutMs, onDeadLetter, durableHolds, consumer, onTerminal, onCall });
    this.broker = new Broker({ clock });
    this.broker.createTopic(MAIN, partitions);
    this.broker.createTopic(REJECTED, partitions);
    this.broker.createTopic(REDRIVE, partitions);
    for (const t of tiers) this.broker.createTopic(tierTopic(t), partitions);
    this.dlq = new DeadLetterQueue({ broker: this.broker, clock, partitions, consumer, onDrop: (e) => this.#dropped(e), ...dlq });
    this.downstream = downstream ?? new Downstream({ clock, rand, ...downstreamOptions });
    this.holds = new Map(); // key -> { key, headId, state, since, parked: [], inDrain, dlqId }
    this.releaseQueues = Array.from({ length: partitions }, () => ({ keys: [], busy: false }));
    this.groups = {};
    this.workers = []; // every live PartitionWorker
    this.memberWorkers = new Map(); // member id -> workers
    this.manualPause = false;
    this.bug = null;
    this.jobs = new Map();
    this.seq = 0;
    this.stats = {
      published: 0, attempts: 0, done: 0, rejected: 0, deadLettered: 0, parked: 0, released: 0, timeouts: 0, lateResponses: 0,
      redeliveries: 0, lostParked: 0, lostHolds: 0, retried: Object.fromEntries(tiers.map((t) => [t.name, 0])), inPlaceRetries: 0, maxHeldKeys: 0, maxParked: 0, parkedNow: 0,
    };
    this.alerts = [];
    this.wakePending = false;
    this.breakers = [];
    if (storm) {
      const { pause = true, cooldownMs = 30_000, maxCooldownMs = 240_000, probe = 50, alert = {}, trip = {} } = storm;
      this.stormAlert = new RateMonitor({ clock, windowMs: 10_000, minCount: 50, minBad: 10, floor: 0.01, factor: 10, ...alert });
      this.alertFiring = false;
      if (pause) {
        this.storm = new Breaker({
          name: 'storm', clock, cooldownMs, maxCooldownMs, probe,
          monitor: new RateMonitor({ clock, windowMs: 10_000, minCount: 50, minBad: 20, floor: 0.05, factor: 10, ...trip }),
          onChange: (to, b) => this.#breakerChanged(to, b),
        });
        this.breakers.push(this.storm);
      }
    }
    if (downstreamBreaker) {
      const { cooldownMs = 2_000, maxCooldownMs = 16_000, probe = 20, trip = {} } = downstreamBreaker;
      this.dsBreaker = new Breaker({
        name: 'downstream', clock, cooldownMs, maxCooldownMs, probe,
        monitor: new RateMonitor({ clock, windowMs: 2_000, bucketMs: 500, minCount: 50, minBad: 25, floor: 0.5, factor: 0, ...trip }),
        onChange: (to, b) => this.#breakerChanged(to, b),
      });
      this.breakers.push(this.dsBreaker);
    }
    this.membersWanted = members;
  }

  // -------------------------------------------------------------------------
  // producing
  // -------------------------------------------------------------------------

  /**
   * Publishes one order event to `orders`, keyed by its order id.
   * @param {object} event
   * @param {{requestId?: string, messageId?: string, producer?: string}} [o]
   * @returns {object} the record
   */
  publish(event, { requestId, messageId, producer = 'order-service' } = {}) {
    const n = ++this.seq;
    const id = messageId ?? `msg-${n.toString(36).padStart(6, '0')}`;
    const key = typeof event?.orderId === 'string' ? event.orderId : `unkeyed-${n}`;
    this.stats.published++;
    return this.broker.publish(MAIN, key, event, {
      'message-id': id, 'idempotency-key': id, 'x-request-id': requestId ?? `req-${n.toString(36)}`, 'published-at': this.clock.now(), schema: SCHEMA, producer,
    });
  }

  // -------------------------------------------------------------------------
  // consumers
  // -------------------------------------------------------------------------

  /** Starts every consumer group. */
  start() {
    this.groups.main = new ConsumerGroup(this.broker, 'order-processor', MAIN);
    const handle = this.strategy === 'in-place' ? (r, d) => this.#handleInPlace(r, d) : (r, d) => this.#handleMain(r, d);
    for (let i = 1; i <= this.membersWanted; i++) this.addMember(`main-${i}`, handle);
    this.tiers.forEach((tier, i) => this.#singleGroup(tierTopic(tier), `retry-${tier.name}`, (r, d) => this.#process(r, `retry.${tier.name}`, i + 1, d)));
    this.#singleGroup(REDRIVE, 'redrive', (r, d) => this.#process(r, 'redrive', 0, d));
    return this;
  }

  #singleGroup(topic, name, handle) {
    const group = new ConsumerGroup(this.broker, name, topic);
    this.groups[name] = group;
    group.join(`${name}-1`, (parts, generation) => {
      for (const p of parts) this.#spawn(group, p, generation, handle, `${name}-1`);
    });
  }

  #spawn(group, partition, generation, handle, member) {
    const w = new PartitionWorker({ broker: this.broker, group, partition, generation, clock: this.clock, handle, gate: () => this.#gate(), name: `${member}/${group.topic}/${partition}` });
    this.workers.push(w);
    if (!this.memberWorkers.has(member)) this.memberWorkers.set(member, []);
    this.memberWorkers.get(member).push(w);
    w.start();
    return w;
  }

  /**
   * Adds a member to the main consumer group (a rebalance: every member
   * stops its workers and starts the partitions it now owns from the
   * committed offsets).
   */
  addMember(id, handle = this.strategy === 'in-place' ? (r, d) => this.#handleInPlace(r, d) : (r, d) => this.#handleMain(r, d)) {
    this.groups.main.join(id, (parts, generation) => {
      for (const w of this.memberWorkers.get(id) ?? []) w.stop();
      this.memberWorkers.set(id, []);
      for (const p of parts) this.#spawn(this.groups.main, p, generation, handle, id);
    });
  }

  /**
   * A main-group member dies: its workers stop without committing, then
   * the group rebalances and the others take its partitions.
   */
  crashMember(id) {
    const owned = new Set(this.groups.main.assignment.get(id) ?? []);
    if (!this.durableHolds) {
      // The hold table and the parking lot lived in this member's memory: gone.
      for (const [key, h] of this.holds) {
        if (!owned.has(this.#mainPartition(key))) continue;
        this.stats.lostParked += h.parked.length;
        this.stats.parkedNow -= h.parked.length;
        this.stats.lostHolds++;
        this.holds.delete(key);
      }
    }
    for (const w of this.memberWorkers.get(id) ?? []) w.crash();
    this.memberWorkers.delete(id);
    this.groups.main.leave(id);
  }

  /** Stops everything (clean). */
  stop() {
    for (const w of this.workers) w.stop();
    for (const b of this.breakers) b.stop();
    for (const j of this.jobs.values()) j.stop();
  }

  // -------------------------------------------------------------------------
  // gate: manual pause and breakers
  // -------------------------------------------------------------------------

  /** @param {boolean} [spend] spend a half-open probe token */
  #gate(spend = true) {
    if (this.manualPause) return false;
    for (const b of this.breakers) if (!b.allow(false)) return false;
    if (spend) for (const b of this.breakers) if (b.state === 'half_open') b.allow(true);
    return true;
  }

  /**
   * A half-open breaker spent a probe token on a message that will never
   * give it an outcome (parked, poison, a retry that is not terminal):
   * give the token back, or the probe would wait forever. If it was the last
   * one, wake the workers that stopped because there was none left: the one
   * that gives it back may have nothing more to read.
   * @param {Breaker|undefined} b
   */
  #refund(b) {
    if (!b || b.state !== 'half_open' || b.budget >= b.probe) return;
    if (b.budget++ > 0 || this.wakePending) return;
    this.wakePending = true;
    this.clock.after(0, () => {
      this.wakePending = false;
      this.#wakeAll();
    });
  }

  #breakerChanged(to, b) {
    const last = b.transitions[b.transitions.length - 1];
    this.logger.warn('breaker', { breaker: b.name, from: last.from, to, ratio: last.ratio });
    if (to !== 'open') this.#wakeAll();
  }

  #wakeAll() {
    for (const w of this.workers) w.wake();
    for (const j of this.jobs.values()) j.wake();
    for (let p = 0; p < this.partitions; p++) this.#pumpRelease(p);
  }

  /** Admin pause (the consumers stop taking new records; in-flight ones finish). */
  pause() {
    this.manualPause = true;
  }

  resume() {
    this.manualPause = false;
    this.#wakeAll();
  }

  /**
   * Plays a bad deploy: `rate` of the messages that match hit a TypeError
   * (null to roll back).
   * @param {number|null} rate
   * @param {(rec: object) => boolean} [match]
   */
  setBug(rate, match = () => true) {
    this.bug = rate === null || rate === undefined ? null : { rate, match };
  }

  // -------------------------------------------------------------------------
  // one attempt
  // -------------------------------------------------------------------------

  /**
   * Validates, then calls the downstream with a timeout.
   * @param {object} rec
   * @param {(err: Error|null) => void} cb
   */
  #attempt(rec, cb) {
    this.stats.attempts++;
    const e = rec.value;
    const problems = validateOrderEvent(e);
    if (problems.length > 0) {
      this.#refund(this.dsBreaker);
      this.#refund(this.storm);
      cb(new SchemaError(problems));
      return;
    }
    if (this.bug && this.bug.match(rec) && hashKey(`${rec.headers['message-id']}/bug`) % 1000 < this.bug.rate * 1000) {
      try {
        enrichForLabel(e);
      } catch (err) {
        this.#refund(this.dsBreaker);
        cb(err);
        return;
      }
    }
    const started = this.clock.now();
    let finished = false;
    const timer = this.clock.after(this.timeoutMs, () => {
      if (finished) return;
      finished = true;
      this.stats.timeouts++;
      this.dsBreaker?.record(true);
      this.onCall(rec, this.clock.now() - started);
      cb(new TimeoutError(this.timeoutMs));
    });
    this.downstream.call({ orderId: e.orderId, seq: e.seq, type: e.type, warehouse: e.warehouse, items: e.items, idempotencyKey: rec.headers['idempotency-key'] }, (err) => {
      if (finished) {
        this.stats.lateResponses++; // the effect happened anyway: the retry will be a duplicate
        return;
      }
      finished = true;
      this.clock.cancel(timer);
      this.dsBreaker?.record(Boolean(err) && classify(err) === 'transient');
      this.onCall(rec, this.clock.now() - started);
      cb(err ?? null);
    });
  }

  #history(rec, err, where) {
    return [...(rec.headers.attempts ?? []), { at: this.clock.now(), where, class: errorClass(err), message: String(err?.message ?? err).slice(0, 200) }];
  }

  // -------------------------------------------------------------------------
  // retry-topics strategy
  // -------------------------------------------------------------------------

  #handleMain(rec, done) {
    if (this.parking) {
      const h = this.holds.get(rec.key);
      if (h) {
        for (const b of this.breakers) this.#refund(b);
        if (h.headId === rec.headers['message-id']) {
          this.stats.redeliveries++; // already moved out (a redelivery after a rebalance)
          done();
          return;
        }
        h.parked.push(rec);
        this.stats.parked++;
        this.stats.parkedNow++;
        if (this.stats.parkedNow > this.stats.maxParked) this.stats.maxParked = this.stats.parkedNow;
        this.logger.info('parked', this.#fields(rec, { behind: h.headId, state: h.state }));
        done();
        return;
      }
    }
    this.#process(rec, 'orders', 0, done);
  }

  /**
   * Processes the head of a key: from `orders`, a retry tier, a redrive or
   * the release of the parking lot. `tier` is how many tiers it has been
   * through (0 for the first attempt and for a redrive).
   */
  #process(rec, where, tier, done) {
    this.#attempt(rec, (err) => {
      if (!err) this.#succeeded(rec, where);
      else this.#failed(rec, err, where, tier);
      done();
    });
  }

  #succeeded(rec, where) {
    this.stats.done++;
    const redriveOf = rec.headers['redrive-of'];
    if (redriveOf) {
      this.dlq.markReplayed(redriveOf);
      this.jobs.get(rec.headers['redrive-job'])?.outcome(redriveOf, 'succeeded');
    }
    if (where !== 'orders' && this.logger.enabled) this.logger.info('succeeded', this.#fields(rec, { where, attempts: (rec.headers.attempts ?? []).length + 1 }));
    this.#terminal(rec, 'done', null, where);
    this.#resolveHead(rec);
  }

  #failed(rec, err, where, tier) {
    const kind = this.classifyErrors ? classify(err) : 'transient';
    const attempts = this.#history(rec, err, where);
    const retrying = kind === 'transient' && tier < this.tiers.length;
    if (rec.headers['redrive-of']) this.jobs.get(rec.headers['redrive-job'])?.outcome(rec.headers['redrive-of'], kind === 'semantic' ? 'rejected' : retrying ? 'retrying' : 'failedAgain');
    if (kind === 'semantic') {
      if (rec.headers['redrive-of']) this.dlq.markReplayed(rec.headers['redrive-of']); // an answer: nothing left to replay
      this.#reject(rec, err, where);
      this.#resolveHead(rec);
      return;
    }
    if (retrying) {
      const t = this.tiers[tier];
      const headers = { ...rec.headers, attempts, 'first-failure-at': rec.headers['first-failure-at'] ?? this.clock.now(), 'not-before': this.clock.now() + t.delayMs, source: rec.headers.source ?? { topic: rec.topic, partition: rec.partition, offset: rec.offset } };
      this.broker.publish(tierTopic(t), rec.key, rec.value, headers);
      this.stats.retried[t.name]++;
      this.#refund(this.storm);
      this.logger.info('retry scheduled', this.#fields(rec, { where, tier: t.name, error: errorClass(err), kind }));
      this.#hold(rec, 'retrying');
      return;
    }
    this.#deadLetter(rec, err, attempts, kind, where);
  }

  #reject(rec, err, where) {
    this.stats.rejected++;
    this.broker.publish(REJECTED, rec.key, { orderId: rec.value?.orderId, seq: rec.value?.seq, code: err.code ?? 'REJECTED', reason: err.message }, { 'message-id': rec.headers['message-id'], 'x-request-id': rec.headers['x-request-id'] });
    this.logger.info('rejected', this.#fields(rec, { code: err.code }));
    this.#terminal(rec, 'rejected', 'semantic', where, err);
  }

  #deadLetter(rec, err, attempts, kind, where) {
    const entry = this.dlq.add(rec, err, attempts);
    this.stats.deadLettered++;
    this.logger.warn('dead-lettered', this.#fields(rec, { dlqId: entry.dlqId, kind, error: entry.error.class, stackHash: entry.error.stackHash, attempts: attempts.length }));
    this.#terminal(rec, 'dlq', kind, where, err);
    if (this.parking && this.onDeadLetter === 'hold') this.#hold(rec, 'dlq', entry.dlqId);
    else this.#resolveHead(rec);
  }

  /** An entry left the DLQ without a replay: a lost message unless someone acts, so it is a log line too. */
  #dropped(e) {
    this.logger.warn(`dlq entry ${e.status}`, { requestId: e.headers['x-request-id'], messageId: e.messageId, key: e.key, dlqId: e.dlqId });
  }

  #terminal(rec, outcome, kind, where, err = null) {
    if (this.stormAlert) {
      this.stormAlert.record(outcome === 'dlq');
      const firing = this.stormAlert.firing();
      if (firing && !this.alertFiring) {
        const w = this.stormAlert.window();
        this.alerts.push({ at: this.clock.now(), dlqRatio: Math.round(w.ratio * 10_000) / 10_000, baseline: Math.round(this.stormAlert.baseline * 100_000) / 100_000, limit: Math.round(this.stormAlert.limit() * 10_000) / 10_000 });
        this.logger.error('DLQ storm', { dlqRatio: w.ratio, baseline: this.stormAlert.baseline });
      }
      this.alertFiring = firing;
    }
    if (this.storm && kind !== 'poison') this.storm.record(outcome === 'dlq' && PAUSABLE.includes(kind));
    this.onTerminal(rec, outcome, kind, where, err);
  }

  // -------------------------------------------------------------------------
  // holds and the parking lot
  // -------------------------------------------------------------------------

  #hold(rec, state, dlqId = null) {
    if (!this.parking) return;
    const id = rec.headers['message-id'];
    let h = this.holds.get(rec.key);
    if (!h) {
      this.holds.set(rec.key, (h = { key: rec.key, headId: id, state, since: this.clock.now(), parked: [], inDrain: false, dlqId }));
      if (this.holds.size > this.stats.maxHeldKeys) this.stats.maxHeldKeys = this.holds.size;
    }
    h.headId = id;
    h.state = state;
    h.dlqId = dlqId;
  }

  /** The head of a key is resolved (done, rejected, or let go): release what waits behind it. */
  #resolveHead(rec) {
    const h = this.holds.get(rec.key);
    if (!h || h.headId !== rec.headers['message-id']) return;
    if (h.parked.length === 0) {
      this.holds.delete(rec.key);
      return;
    }
    h.state = 'draining';
    h.headId = null;
    h.dlqId = null;
    if (!h.inDrain) {
      h.inDrain = true;
      const p = this.#mainPartition(rec.key); // every topic has the same partitions and hash
      this.releaseQueues[p].keys.push(rec.key);
      this.#pumpRelease(p);
    }
  }

  #mainPartition(key) {
    return hashKey(key) % this.partitions;
  }

  /** One release worker per partition drains held keys, one key at a time, in park order. */
  #pumpRelease(p) {
    const q = this.releaseQueues[p];
    if (q.busy || q.keys.length === 0) return;
    if (!this.#gate(false)) return; // woken again by #wakeAll
    q.busy = true;
    const key = q.keys.shift();
    this.clock.after(0, () => this.#drainKey(p, key));
  }

  #drainKey(p, key) {
    const q = this.releaseQueues[p];
    const h = this.holds.get(key);
    const finish = () => {
      q.busy = false;
      this.#pumpRelease(p);
    };
    if (!h || h.state !== 'draining') {
      if (h) h.inDrain = false;
      finish();
      return;
    }
    if (h.parked.length === 0) {
      this.holds.delete(key);
      finish();
      return;
    }
    if (!this.#gate()) {
      // Paused mid-drain: put the key back at the front and wait for a wake.
      q.keys.unshift(key);
      q.busy = false;
      return;
    }
    const rec = h.parked.shift();
    this.stats.parkedNow--;
    this.stats.released++;
    h.headId = rec.headers['message-id'];
    h.state = 'releasing';
    this.#process(rec, 'parking', 0, () => {
      const now = this.holds.get(key);
      if (now && now.state === 'draining') this.#drainKey(p, key);
      else {
        if (now) now.inDrain = false;
        finish();
      }
    });
  }

  // -------------------------------------------------------------------------
  // in-place strategy
  // -------------------------------------------------------------------------

  #handleInPlace(rec, done) {
    const { maxAttempts } = this.inPlace;
    let n = 0;
    let previous = this.inPlace.baseMs;
    let attempts = rec.headers.attempts ?? [];
    const once = () => {
      this.#attempt(rec, (err) => {
        n++;
        if (!err) {
          this.#succeeded(rec, n > 1 ? 'in-place' : 'orders');
          done();
          return;
        }
        const kind = this.classifyErrors ? classify(err) : 'transient';
        attempts = [...attempts, { at: this.clock.now(), where: 'orders', class: errorClass(err), message: String(err.message).slice(0, 200) }];
        if (kind === 'semantic') {
          this.#reject(rec, err, 'orders');
        } else if (kind === 'transient' && n < maxAttempts) {
          this.stats.inPlaceRetries++;
          previous = backoffMs(n, this.inPlace, this.rand, previous);
          this.clock.after(previous, once); // the whole partition waits here
          return;
        } else {
          const entry = this.dlq.add(rec, err, attempts);
          this.stats.deadLettered++;
          this.#terminal(rec, 'dlq', classify(err), 'orders', err);
          this.logger.warn('dead-lettered', this.#fields(rec, { dlqId: entry.dlqId, kind: classify(err), attempts: n }));
        }
        done();
      });
    };
    once();
  }

  // -------------------------------------------------------------------------
  // redrive and inspection helpers
  // -------------------------------------------------------------------------

  /** Registers a redrive job (see redrive.js) so its outcomes are counted. */
  registerJob(job) {
    this.jobs.set(job.id, job);
  }

  /**
   * Gate for redrive workers (the same breakers and pause). It spends no probe
   * token: reading a DLQ entry has no outcome, so the token would never come
   * back. The replay spends one when the processor reads it from orders.redrive.
   */
  gate() {
    return this.#gate(false);
  }

  /** Releases the parked records behind a dead letter the operator discarded. */
  discard(dlqId) {
    const e = this.dlq.discard(dlqId);
    if (!e) return undefined;
    this.#resolveHead({ key: e.key, headers: { 'message-id': e.messageId }, topic: null });
    return e;
  }

  /** An entry with what waits behind it. */
  describe(entry) {
    const h = this.holds.get(entry.key);
    return { ...entry, parkedBehind: h && h.headId === entry.messageId ? h.parked.length : 0 };
  }

  #fields(rec, extra) {
    return { requestId: rec.headers['x-request-id'], messageId: rec.headers['message-id'], key: rec.key, topic: rec.topic, partition: rec.partition, offset: rec.offset, ...extra };
  }

  /** Records waiting in every consumed topic. */
  lag() {
    const out = {};
    for (const g of Object.values(this.groups)) out[g.topic] = g.lag();
    return out;
  }

  /** @returns {number} */
  totalLag() {
    let n = 0;
    for (const g of Object.values(this.groups)) n += g.lag();
    return n;
  }

  get heldKeys() {
    return this.holds.size;
  }

  get parkedNow() {
    return this.stats.parkedNow;
  }
}

/** @param {ConstructorParameters<typeof Pipeline>[0]} o */
export const createPipeline = (o) => new Pipeline(o);
