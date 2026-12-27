/**
 * Redrive: inspect the DLQ, fix and replay.
 *
 * A job is a consumer group over the partitioned DLQ topic, so several
 * workers can share a large redrive and a crashed worker's partitions move
 * to the others (a rebalance). Each worker reads its DLQ partitions up to
 * where they stood when the job started, and for every entry:
 *
 * 1. skips it unless it matches the filter (kind, error class, stack hash,
 *    key), is still `open` and is not claimed by another job (so two jobs
 *    never replay the same entry, also when they run side by side);
 * 2. skips it if the job already replayed a message with the same
 *    idempotency key (a producer duplicate that was dead-lettered twice);
 * 3. applies the named fix, if any, and checks the schema again (an entry
 *    that is still invalid stays in the DLQ, counted). A dry run stops
 *    here: it counts and changes nothing;
 * 4. waits for a token from the job's token bucket (`ratePerSec`), so the
 *    replay cannot overload the downstream that live traffic also needs,
 *    and for the pipeline's gate (a paused pipeline or an open breaker
 *    pauses the redrive too), then claims the entry;
 * 5. publishes it to `orders.redrive` with the same message id and
 *    idempotency key (the downstream dedupes on it), its attempt history,
 *    and `redrive-of` pointing back at the entry.
 *
 * The entry's status (`replaying`) is written with the worker's offset
 * commit, every `commitEvery` entries, as a real redrive tool that keeps
 * its progress in the consumer offsets would. A worker that dies between
 * two commits leaves entries it already replayed as `open`; the next owner
 * replays them again, and the downstream's idempotency absorbs the second
 * copy. The pipeline marks the entry `replayed` when its replay is done (or
 * is rejected by a business rule, which is an answer too) and releases the
 * parked records of its key. A replay that fails for good reopens the entry,
 * and a commit that comes after that leaves it open.
 * @module redrive
 *
 * Author: Animesh Kumar Dubey
 */

import { TokenBucket } from './backoff.js';
import { ConsumerGroup } from './broker.js';
import { PartitionWorker } from './consumer.js';
import { DeadLetterQueue, DLQ_TOPIC } from './dlq.js';
import { FIXES, validateOrderEvent } from './messages.js';
import { REDRIVE } from './pipeline.js';

let jobSeq = 0;

export class RedriveJob {
  /**
   * @param {object} o
   * @param {import('./pipeline.js').Pipeline} o.pipeline
   * @param {string} [o.id]
   * @param {object} [o.filter] {kind, errorClass, stackHash, key}
   * @param {string|null} [o.fix] a name from FIXES
   * @param {number} [o.ratePerSec] Infinity for no limit
   * @param {number} [o.burst]
   * @param {number} [o.workers]
   * @param {number} [o.commitEvery]
   * @param {boolean} [o.dryRun] count what would be replayed, publish nothing
   * @param {boolean} [o.force] replay entries whatever their status (replaying an archive export)
   * @param {number} [o.maxMessages]
   */
  constructor({ pipeline, id, filter = {}, fix = null, ratePerSec = 50, burst = 1, workers = 1, commitEvery = 20, dryRun = false, force = false, maxMessages = Infinity }) {
    if (fix !== null && !Object.hasOwn(FIXES, fix)) throw new RangeError(`unknown fix ${fix}; known: ${Object.keys(FIXES).join(', ')}`);
    if (!(ratePerSec > 0)) throw new RangeError('ratePerSec must be positive');
    if (!Number.isInteger(workers) || workers < 1 || workers > 64) throw new RangeError('workers must be 1 to 64');
    Object.assign(this, { pipeline, filter, fix, ratePerSec, workers, commitEvery, dryRun, force, maxMessages });
    this.id = id ?? `job-${++jobSeq}`;
    this.clock = pipeline.clock;
    this.dlq = pipeline.dlq;
    this.broker = pipeline.broker;
    this.match = DeadLetterQueue.matcher({ ...filter, status: 'any' });
    this.bucket = new TokenBucket(this.clock, ratePerSec, burst);
    this.state = 'created';
    this.memberWorkers = new Map();
    this.pending = new Map(); // worker -> [dlqId] statuses not yet written
    this.seenKeys = new Set();
    this.recent = []; // publish times of the last RATE_WINDOW_MS, for replaysPerSec()
    this.outcomes = new Map(); // dlqId -> published | succeeded | retrying | failedAgain | rejected
    this.stats = { read: 0, matched: 0, skippedStatus: 0, deduped: 0, stillInvalid: 0, wouldReplay: 0, replayed: 0, replayedAgain: 0, crashes: 0 };
  }

  start() {
    this.state = 'running';
    this.startedAt = this.clock.now();
    this.pipeline.registerJob(this);
    this.group = new ConsumerGroup(this.broker, `redrive-${this.id}`, DLQ_TOPIC);
    const n = this.broker.partitionCount(DLQ_TOPIC);
    this.endAt = Array.from({ length: n }, (_, p) => this.broker.endOffset(DLQ_TOPIC, p));
    // Join every worker before any of them reads, so the job does not start
    // with a rebalance that re-reads what the first worker had not committed.
    this.joining = new Map();
    for (let i = 1; i <= this.workers; i++) this.addWorker(`${this.id}-w${i}`);
    const initial = this.joining;
    this.joining = null;
    for (const [member, [parts, generation]] of initial) this.#assign(member, parts, generation);
    this.#checkDone();
    return this;
  }

  /** A worker joins (rebalance). */
  addWorker(member) {
    this.group.join(member, (parts, generation) => {
      if (this.joining) this.joining.set(member, [parts, generation]);
      else this.#assign(member, parts, generation);
    });
  }

  #assign(member, parts, generation) {
    {
      for (const w of this.memberWorkers.get(member) ?? []) w.stop();
      const list = [];
      this.memberWorkers.set(member, list);
      for (const p of parts) {
        const w = new PartitionWorker({
          broker: this.broker, group: this.group, partition: p, generation, clock: this.clock, commitEvery: this.commitEvery, stopAt: this.endAt[p], name: `${member}/${p}`,
          gate: () => this.state === 'running' && this.pipeline.gate(),
          handle: (rec, done) => this.#handle(w, rec, done),
          onCommit: () => this.#flush(w),
          onEnd: () => this.#checkDone(),
        });
        this.pending.set(w, []);
        list.push(w);
        w.start();
      }
    }
  }

  /** A worker dies between two commits: its unwritten statuses are lost; the others take its partitions. */
  crashWorker(member) {
    for (const w of this.memberWorkers.get(member) ?? []) {
      w.crash();
      this.pending.delete(w);
    }
    this.memberWorkers.delete(member);
    this.stats.crashes++;
    this.group.leave(member);
  }

  /** Stops the job (what was replayed stays replayed). */
  stop() {
    if (this.state !== 'running') return;
    for (const list of this.memberWorkers.values()) for (const w of list) w.stop();
    this.state = 'stopped';
    this.finishedAt = this.clock.now();
  }

  /** Wakes the job's workers (after a pause or a breaker closed). */
  wake() {
    for (const list of this.memberWorkers.values()) for (const w of list) w.wake();
  }

  #flush(w) {
    const list = this.pending.get(w);
    if (!list) return;
    // A replay can fail again before this commit; its entry is open again and must stay so.
    for (const id of list) if (this.outcomes.get(id) !== 'failedAgain') this.dlq.markReplaying(id, this.id);
    list.length = 0;
  }

  #checkDone() {
    if (this.state !== 'running') return;
    for (let p = 0; p < this.endAt.length; p++) if (this.group.position(p) < this.endAt[p]) return;
    this.state = 'done';
    this.finishedAt = this.clock.now();
  }

  #handle(w, rec, done) {
    this.stats.read++;
    const entry = this.dlq.get(rec.value.dlqId);
    if (!entry || !this.match(entry)) {
      done();
      return;
    }
    this.stats.matched++;
    if (!this.force && !this.dlq.isFree(entry.dlqId, this.id)) {
      this.stats.skippedStatus++;
      done();
      return;
    }
    if (this.seenKeys.has(entry.idempotencyKey) && this.outcomes.get(entry.dlqId) === undefined) {
      this.stats.deduped++;
      if (!this.dryRun) this.dlq.discard(entry.dlqId); // its twin carries the replay
      done();
      return;
    }
    const payload = this.fix ? FIXES[this.fix](entry.payload) : entry.payload;
    if (validateOrderEvent(payload).length > 0) {
      this.stats.stillInvalid++;
      done();
      return;
    }
    if ((this.dryRun ? this.stats.wouldReplay : this.stats.replayed) >= this.maxMessages) {
      done();
      return;
    }
    if (this.dryRun) {
      this.stats.wouldReplay++;
      this.seenKeys.add(entry.idempotencyKey);
      done();
      return;
    }
    this.bucket.take(() => {
      if (w.stopped) return; // crashed while waiting for a token
      // While it waited, the other partitions may have filled the sample, and
      // another job, an operator or a limit may have taken the entry.
      if (this.stats.replayed >= this.maxMessages) {
        done();
        return;
      }
      if (!this.force && !this.dlq.claim(entry.dlqId, this.id)) {
        this.stats.skippedStatus++;
        done();
        return;
      }
      if (this.outcomes.has(entry.dlqId)) this.stats.replayedAgain++;
      this.seenKeys.add(entry.idempotencyKey);
      this.outcomes.set(entry.dlqId, 'published');
      this.stats.replayed++;
      this.recent.push(this.clock.now());
      this.broker.publish(REDRIVE, entry.key, payload, {
        ...entry.headers, attempts: entry.attempts, 'first-failure-at': entry.firstFailureAt, source: entry.source, 'redrive-of': entry.dlqId, 'redrive-job': this.id,
      });
      this.pending.get(w)?.push(entry.dlqId);
      done();
    });
  }

  /** Replays published per second over the last 10 s (the redrive rate on GET /metrics). */
  replaysPerSec(windowMs = 10_000) {
    const from = this.clock.now() - windowMs;
    let i = 0;
    while (i < this.recent.length && this.recent[i] < from) i++;
    if (i > 0) this.recent.splice(0, i);
    return this.recent.length / (windowMs / 1000);
  }

  /** Called by the pipeline with what became of one replay. */
  outcome(dlqId, result) {
    this.outcomes.set(dlqId, result);
  }

  /** @returns {object} */
  summary() {
    const outcomes = { published: 0, succeeded: 0, retrying: 0, failedAgain: 0, rejected: 0 };
    for (const v of this.outcomes.values()) outcomes[v]++;
    const elapsed = ((this.finishedAt ?? this.clock.now()) - (this.startedAt ?? this.clock.now())) / 1000;
    return {
      id: this.id, state: this.state, filter: this.filter, fix: this.fix, ratePerSec: this.ratePerSec === Infinity ? 'unlimited' : this.ratePerSec, workers: this.workers, dryRun: this.dryRun,
      ...this.stats, outcomes, elapsedSec: Math.round(elapsed * 100) / 100,
    };
  }
}

/** Creates and starts a job. */
export const startRedrive = (pipeline, options = {}) => new RedriveJob({ pipeline, ...options }).start();
