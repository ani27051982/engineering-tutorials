/**
 * `PartitionWorker`: reads one partition of one topic, one record at a
 * time, in offset order, and commits after each record (or every N).
 *
 * One worker per partition is what gives per-key order, and also what
 * makes head-of-line blocking possible: while the worker retries the record
 * at its head, nothing behind it in that partition moves.
 *
 * - `handle(record, done)` does the work and calls `done()` (at once or
 *   later on the clock). The worker then moves to the next offset.
 * - A record with a `not-before` header (a retry tier) is not handled
 *   before that time; the worker sleeps until then. Tiers use one fixed
 *   delay each, so the head is always the first record due.
 * - `gate()` is asked before every record; when it says no (a breaker is
 *   open, or a half-open breaker has spent its probe budget) the worker
 *   stops and `wake()` starts it again.
 * - `stopAt` makes the worker finish at an offset (a redrive job reads the
 *   DLQ up to where it stood when the job started).
 * - `crash()` stops without committing the last uncommitted records, so
 *   the next owner reads them again (at least once).
 * @module consumer
 *
 * Author: Animesh Kumar Dubey
 */

export class PartitionWorker {
  /**
   * @param {object} o
   * @param {import('./broker.js').Broker} o.broker
   * @param {import('./broker.js').ConsumerGroup} o.group
   * @param {number} o.partition
   * @param {number} o.generation
   * @param {object} o.clock
   * @param {(record: object, done: () => void) => void} o.handle
   * @param {(worker: PartitionWorker) => boolean} [o.gate]
   * @param {number} [o.commitEvery]
   * @param {(offsets: number) => void} [o.onCommit] called with the committed offset
   * @param {number} [o.stopAt] end offset (exclusive); default: never stop
   * @param {() => void} [o.onEnd] called once when stopAt is reached
   * @param {string} [o.name]
   */
  constructor({ broker, group, partition, generation, clock, handle, gate = () => true, commitEvery = 1, onCommit = () => {}, stopAt = Infinity, onEnd = () => {}, name = '' }) {
    Object.assign(this, { broker, group, topic: group.topic, partition, generation, clock, handle, gate, commitEvery, onCommit, stopAt, onEnd, name });
    this.pos = 0;
    this.committedPos = 0;
    this.running = false;
    this.stopped = true;
    this.waiting = false;
    this.timer = null;
    this.blocked = false;
    this.ended = false;
    this.stats = { handled: 0, commits: 0, fenced: 0 };
  }

  /** Starts from the group's committed offset. */
  start() {
    this.stopped = false;
    this.pos = this.group.position(this.partition);
    this.committedPos = this.pos;
    this.pump();
    return this;
  }

  /** Clean stop: commits what was handled. */
  stop() {
    if (this.stopped) return;
    this.#commit();
    this.stopped = true;
    if (this.timer) this.clock.cancel(this.timer);
    this.timer = null;
  }

  /** Dies: whatever was handled since the last commit will be read again by the next owner. */
  crash() {
    this.stopped = true;
    if (this.timer) this.clock.cancel(this.timer);
    this.timer = null;
  }

  /** Called when the gate may say yes again. */
  wake() {
    if (this.blocked) {
      this.blocked = false;
      this.pump();
    }
  }

  #commit() {
    if (this.pos === this.committedPos) return;
    if (this.group.commit(this.generation, this.partition, this.pos)) {
      this.committedPos = this.pos;
      this.stats.commits++;
      this.onCommit(this.pos);
    } else this.stats.fenced++;
  }

  /** Records between the committed offset and the end of the partition. */
  lag() {
    return this.broker.endOffset(this.topic, this.partition) - this.committedPos;
  }

  pump() {
    if (this.running || this.stopped) return;
    this.running = true;
    for (;;) {
      if (this.stopped) break;
      if (this.pos >= this.stopAt) {
        this.#commit();
        if (!this.ended) {
          this.ended = true;
          this.onEnd();
        }
        break;
      }
      const rec = this.broker.read(this.topic, this.partition, this.pos);
      if (!rec) {
        if (!this.waiting) {
          this.waiting = true;
          this.broker.waitFor(this.topic, this.partition, () => {
            this.waiting = false;
            this.pump();
          });
        }
        break;
      }
      const due = rec.headers['not-before'];
      if (due !== undefined && due > this.clock.now()) {
        if (!this.timer) {
          this.timer = this.clock.after(due - this.clock.now(), () => {
            this.timer = null;
            this.pump();
          });
        }
        break;
      }
      if (!this.gate(this)) {
        this.blocked = true;
        break;
      }
      let sync = true;
      let finished = false;
      this.handle(rec, () => {
        if (finished) throw new Error('done() called twice');
        finished = true;
        if (this.stopped) return;
        this.pos = rec.offset + 1;
        this.stats.handled++;
        if (this.pos - this.committedPos >= this.commitEvery) this.#commit();
        if (!sync) {
          this.running = false;
          this.pump();
        }
      });
      sync = false;
      if (!finished) return; // still running; done() pumps again
    }
    this.running = false;
  }
}
