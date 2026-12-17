/**
 * Bulkhead pattern: isolate each dependency in its own pool of concurrent
 * calls, so a slow `payments` dependency cannot use up `catalog`'s capacity.
 *
 *   acquire(id)  slot free                         -> 'active'   (runs now)
 *                all slots busy, queue has room    -> 'queued'   (FIFO, waits)
 *                all slots busy, queue full        -> 'rejected' (fail fast, counted)
 *   release(id)  queue not empty -> the OLDEST queued call takes the slot
 *
 * Invariant: the queue is only non-empty while every slot is taken, so a new
 * call never overtakes a waiting one. `acquire`/`release` model calls that
 * span time; {@link Bulkhead#execute} wraps one async call and rejects at once
 * when no slot is free (it never queues). In Node the slot stays taken until
 * the returned promise settles, so concurrent requests really do compete for
 * slots. Behaviour matches `fixtures/regression/bulkhead.json`.
 *
 * @module microservices/bulkhead/bulkhead
 *
 * @author Animesh Kumar Dubey
 */

/** Outcomes of {@link Bulkhead#acquire} (the fixture spelling). */
export const Admission = Object.freeze({
  ACTIVE: 'active',
  QUEUED: 'queued',
  REJECTED: 'rejected',
});

/** Thrown by {@link Bulkhead#execute} when no slot is free. `statusCode = 503`. */
export class BulkheadFullError extends Error {
  /** @param {string} bulkhead name of the full bulkhead */
  constructor(bulkhead) {
    super(`bulkhead '${bulkhead}' is full`);
    this.name = 'BulkheadFullError';
    this.bulkhead = bulkhead;
    this.statusCode = 503;
  }
}

/** One isolated pool: `maxConcurrent` slots plus a FIFO queue of `maxQueue` waiting calls. */
export class Bulkhead {
  #active = new Set();
  #queue = [];
  #rejected = 0;
  #nextExecuteId = 0;

  /**
   * @param {string} name the dependency this bulkhead protects
   * @param {number} maxConcurrent slots (integer >= 1)
   * @param {number} maxQueue waiting calls allowed (integer >= 0)
   */
  constructor(name, maxConcurrent, maxQueue) {
    if (!Number.isInteger(maxConcurrent) || maxConcurrent < 1 || !Number.isInteger(maxQueue) || maxQueue < 0) {
      throw new RangeError('maxConcurrent must be >= 1 and maxQueue >= 0');
    }
    this.name = name;
    this.maxConcurrent = maxConcurrent;
    this.maxQueue = maxQueue;
  }

  /** @returns {number} calls holding a slot */
  get activeCount() {
    return this.#active.size;
  }

  /** @returns {number} calls waiting for a slot */
  get queuedCount() {
    return this.#queue.length;
  }

  /** @returns {number} calls turned away since creation */
  get rejectedCount() {
    return this.#rejected;
  }

  /** @returns {boolean} true when every slot is taken (a health check reports this) */
  get isSaturated() {
    return this.#active.size === this.maxConcurrent;
  }

  /**
   * Admits, queues or rejects a call.
   * @param {string} callId caller-chosen id
   * @returns {string} one of {@link Admission}
   * @throws {Error} if `callId` is already active or queued
   */
  acquire(callId) {
    if (this.#active.has(callId) || this.#queue.includes(callId)) {
      throw new Error(`call '${callId}' is already in bulkhead '${this.name}'`);
    }
    if (this.#active.size < this.maxConcurrent) {
      this.#active.add(callId);
      return Admission.ACTIVE;
    }
    if (this.#queue.length < this.maxQueue) {
      this.#queue.push(callId);
      return Admission.QUEUED;
    }
    this.#rejected += 1;
    return Admission.REJECTED;
  }

  /**
   * Frees an active call's slot and hands it to the oldest queued call.
   * @param {string} callId id of an active call
   * @returns {string | null} the id that now holds the slot, or null when nobody was waiting
   * @throws {Error} if `callId` is not active (unknown or only queued)
   */
  release(callId) {
    if (!this.#active.delete(callId)) {
      throw new Error(`call '${callId}' is not active in bulkhead '${this.name}'`);
    }
    // Hand the slot over directly: FIFO is what makes the queue fair.
    const promoted = this.#queue.shift();
    if (promoted === undefined) return null;
    this.#active.add(promoted);
    return promoted;
  }

  /**
   * Runs `operation` in a free slot and releases the slot when it settles.
   * @template T
   * @param {() => T | Promise<T>} operation the call to protect
   * @returns {Promise<T>} its result
   * @throws {BulkheadFullError} when no slot is free (operation not run)
   */
  async execute(operation) {
    // A free slot implies an empty queue, so taking it never overtakes a waiting call.
    if (this.#active.size >= this.maxConcurrent) {
      this.#rejected += 1;
      throw new BulkheadFullError(this.name);
    }
    // The NUL prefix cannot clash with any id a caller would choose.
    this.#nextExecuteId += 1;
    const callId = `\0execute-${this.#nextExecuteId}`;
    this.#active.add(callId);
    try {
      return await operation();
    } finally {
      this.release(callId);
    }
  }
}

/** One {@link Bulkhead} per downstream dependency, looked up by name. */
export class BulkheadRegistry {
  #bulkheads = new Map();

  /**
   * Creates the bulkhead for a dependency.
   * @param {string} name
   * @param {number} maxConcurrent
   * @param {number} maxQueue
   * @returns {Bulkhead}
   * @throws {Error} on a duplicate name; RangeError on invalid limits
   */
  register(name, maxConcurrent, maxQueue) {
    if (this.#bulkheads.has(name)) throw new Error(`bulkhead '${name}' already registered`);
    const bulkhead = new Bulkhead(name, maxConcurrent, maxQueue);
    this.#bulkheads.set(name, bulkhead);
    return bulkhead;
  }

  /**
   * @param {string} name
   * @returns {Bulkhead}
   * @throws {Error} for an unknown name
   */
  get(name) {
    const bulkhead = this.#bulkheads.get(name);
    if (!bulkhead) throw new Error(`no bulkhead named '${name}'`);
    return bulkhead;
  }

  /** @returns {string[]} registered names, sorted */
  names() {
    return [...this.#bulkheads.keys()].sort();
  }
}

/**
 * Runnable demo: two dependencies get separate bulkheads from one registry.
 * The `payments` pool fills up (one active, one queued, the rest rejected)
 * and releases hand the slot to the oldest waiter, while `catalog` keeps
 * serving calls through `execute()` the whole time: one slow dependency
 * cannot use up every slot. Calls are held open with promises the demo
 * resolves itself, so there are no timers.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/bulkhead/bulkhead.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Bulkhead: one pool per dependency ==');
  const registry = new BulkheadRegistry();
  const payments = registry.register('payments', 1, 1);
  const catalog = registry.register('catalog', 2, 0);
  console.log(`names() -> [${registry.names().join(', ')}]`);
  for (const id of ['p1', 'p2', 'p3']) {
    console.log(`payments.acquire('${id}') -> ${payments.acquire(id)}`);
  }
  console.log(`payments: active ${payments.activeCount}, queued ${payments.queuedCount}, rejected ${payments.rejectedCount}, saturated ${payments.isSaturated}`);
  // Payments is full, but its pool is separate, so catalog still has room.
  console.log(`catalog.execute(fetch sku-1) while payments is full -> ${await catalog.execute(() => 'page for sku-1')}`);
  console.log(`payments.release('p1') -> ${payments.release('p1')} promoted (FIFO)`);
  console.log(`payments.release('p2') -> ${payments.release('p2')}`);

  // execute() holds its slot until the operation settles.
  const gates = [];
  const slow = () => new Promise((resolve) => gates.push(resolve));
  const first = catalog.execute(slow);
  const second = catalog.execute(slow);
  console.log(`two slow catalog calls in flight -> active ${catalog.activeCount}, saturated ${catalog.isSaturated}`);
  try {
    await catalog.execute(() => 'third');
  } catch (err) {
    console.log(`third catalog call -> error: ${err.name}: ${err.message} (status ${err.statusCode})`);
  }
  gates.forEach((resolve, i) => resolve(`slow ${i + 1} done`));
  console.log(`after both finish -> ${await first}, ${await second}; active ${catalog.activeCount}`);
  // A failing operation still gives its slot back (release runs in finally).
  try {
    await catalog.execute(() => {
      throw new Error('catalog 500');
    });
  } catch (err) {
    console.log(`failing execute -> error: ${err.message}; active ${catalog.activeCount}`);
  }
  try {
    payments.release('p9');
  } catch (err) {
    console.log(`payments.release('p9') -> error: ${err.name}: ${err.message}`);
  }
  try {
    registry.get('shipping');
  } catch (err) {
    console.log(`registry.get('shipping') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
