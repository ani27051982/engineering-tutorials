/**
 * A small workflow engine in the style of a step-function state machine:
 * the workflow is data, the engine invokes functions for its steps, waits
 * for each result (paying nothing while it waits), retries with backoff,
 * catches failures into a compensation branch, and fans out with a `map`
 * state under a concurrency limit.
 *
 * State types:
 *   task     { fn, next | end, retry?, catch?, resultKey? }
 *   map      { itemsKey, fn, maxConcurrency, next | end, retry?, catch?, resultKey? }
 *   succeed  {}
 *   fail     { error }
 * retry: { maxAttempts, intervalMs, backoffRate, retryOn? }   (retryOn lists outcomes or error
 *        names to retry, such as 'throttled' or 'timeout'; without it every non-ok outcome is retried)
 * catch: { next }                                    (after the retries run out)
 *
 * Every task gets the workflow's data plus `executionId`, which the caller's
 * input cannot set: a step uses it to mark what it did as this execution's
 * (the charge does, so that a compensation pays back only its own charge).
 *
 * Every state entered is one *transition* (the unit a standard workflow is
 * billed by). The execution keeps a history, the GB-seconds of the
 * invocations it made and how many of them were cold.
 *
 * The alternative is a function that calls the next function and waits:
 * the caller is billed for every millisecond it waits, its own timeout must
 * cover the whole chain, and a retry of the caller repeats every step.
 * `start(..., { parentMemoryMb })` adds that waiting caller's cost, so the
 * two can be compared on the same steps.
 * @module orchestrator
 *
 * @author Animesh Kumar Dubey
 */

import { silentLogger } from './log.js';
import { OUTCOME } from './platform.js';

const r2 = (x) => Math.round(x * 100) / 100;

/** Runs workflows on a platform. */
export class Orchestrator {
  /**
   * @param {object} o
   * @param {import('./platform.js').Platform} o.platform
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {object} [o.logger]
   * @param {number} [o.maxHistory] executions kept for GET
   */
  constructor({ platform, clock, logger = silentLogger, maxHistory = 10_000 }) {
    Object.assign(this, { platform, clock, logger, maxHistory });
    this.executions = new Map();
    this.byKey = new Map(); // dedupe key -> its latest execution
    this.next = 1;
    this.timers = new Set();
    this.stats = { started: 0, succeeded: 0, failed: 0, transitions: 0, failedIn: {} };
  }

  /**
   * Starts an execution. With a `dedupeKey`, a start that repeats the key of
   * an execution that is running or has succeeded returns that one instead
   * (as naming an execution does on a managed service), so a client that
   * retries a start cannot run the steps, or their compensation, twice. A
   * failed one may be started again.
   * @param {object} machine { name, startAt, states }
   * @param {object} input
   * @param {{executionId?: string, dedupeKey?: string|null, parentMemoryMb?: number, onDone?: (exec: object) => void}} [opts]
   * @returns {object} the execution (filled in as it runs)
   */
  start(machine, input, { executionId, dedupeKey = null, parentMemoryMb = 0, onDone = null } = {}) {
    const same = dedupeKey === null ? null : this.byKey.get(dedupeKey);
    if (same && same.status !== 'FAILED') return same;
    const id = executionId ?? `exec-${String(this.next++).padStart(6, '0')}`;
    const exec = {
      id, workflow: machine.name, status: 'RUNNING', input, data: { ...input }, history: [], startedAt: this.clock.now(), endedAt: null,
      transitions: 0, invocations: 0, coldStarts: 0, throttles: 0, retries: 0, gbSeconds: 0, maxParallel: 0, running: 0, parentMemoryMb, onDone, dedupeKey, error: null,
    };
    this.executions.set(id, exec);
    if (dedupeKey !== null) this.byKey.set(dedupeKey, exec);
    if (this.executions.size > this.maxHistory) {
      const [oldId, old] = this.executions.entries().next().value;
      this.executions.delete(oldId);
      if (this.byKey.get(old.dedupeKey) === old) this.byKey.delete(old.dedupeKey);
    }
    this.stats.started++;
    this.#event(exec, 'ExecutionStarted', null);
    this.#enter(exec, machine, machine.startAt);
    return exec;
  }

  /** @param {string} id */
  get(id) {
    return this.executions.get(id) ?? null;
  }

  /** Cancels pending retry timers (shutdown). */
  stop() {
    for (const t of this.timers) this.clock.cancel(t);
    this.timers.clear();
  }

  /** The public view of an execution. */
  view(exec) {
    const { onDone, data, running, dedupeKey, ...rest } = exec;
    return { ...rest, output: exec.status === 'RUNNING' ? null : data, durationMs: exec.endedAt === null ? null : r2(exec.endedAt - exec.startedAt) };
  }

  #event(exec, type, state, detail = undefined) {
    const e = { atMs: r2(this.clock.now() - exec.startedAt), type, ...(state ? { state } : {}), ...(detail !== undefined ? { detail } : {}) };
    exec.history.push(e);
    if (this.logger.enabled) this.logger.info('workflow', { executionId: exec.id, requestId: exec.id, workflow: exec.workflow, ...e });
  }

  #later(ms, fn) {
    const t = this.clock.after(ms, () => {
      this.timers.delete(t);
      fn();
    });
    this.timers.add(t);
  }

  /** `state` is where a failed execution ended (a fixed set of names, so it can label a metric). */
  #end(exec, status, error = null, state = null) {
    if (exec.status !== 'RUNNING') return;
    exec.status = status;
    exec.endedAt = this.clock.now();
    exec.error = error;
    if (exec.parentMemoryMb) exec.parentGbSeconds = r2(((exec.endedAt - exec.startedAt) / 1000) * (exec.parentMemoryMb / 1024));
    exec.gbSeconds = r2(exec.gbSeconds);
    this.stats[status === 'SUCCEEDED' ? 'succeeded' : 'failed']++;
    if (status === 'FAILED') this.stats.failedIn[state] = (this.stats.failedIn[state] ?? 0) + 1;
    this.#event(exec, status === 'SUCCEEDED' ? 'ExecutionSucceeded' : 'ExecutionFailed', null, error ?? undefined);
    exec.onDone?.(exec);
  }

  #enter(exec, machine, name) {
    const s = machine.states[name];
    if (!s) return this.#end(exec, 'FAILED', `no state ${name}`, name);
    exec.transitions++;
    this.stats.transitions++;
    this.#event(exec, 'StateEntered', name);
    const after = (ok, value, error) => {
      if (ok) {
        if (s.resultKey) exec.data[s.resultKey] = value;
        if (s.end) return this.#end(exec, 'SUCCEEDED');
        return this.#enter(exec, machine, s.next);
      }
      if (s.catch) {
        exec.data.error = error;
        this.#event(exec, 'CatchTaken', name, error);
        return this.#enter(exec, machine, s.catch.next);
      }
      return this.#end(exec, 'FAILED', error, name);
    };
    if (s.type === 'succeed') return this.#end(exec, 'SUCCEEDED');
    if (s.type === 'fail') return this.#end(exec, 'FAILED', s.error ?? 'failed', name);
    if (s.type === 'task') return this.#task(exec, name, s.fn, { ...exec.data, executionId: exec.id }, s.retry, (ok, v, e) => after(ok, v, e));
    if (s.type === 'map') return this.#map(exec, name, s, after);
    return this.#end(exec, 'FAILED', `unknown state type ${s.type}`, name);
  }

  /** One invocation with the state's retry policy. */
  #task(exec, state, fn, event, retry, done, label = state, attempt = 1) {
    exec.invocations++;
    exec.running++;
    if (exec.running > exec.maxParallel) exec.maxParallel = exec.running;
    this.#event(exec, 'TaskScheduled', label, attempt > 1 ? { attempt } : undefined);
    // `Reserve[0]` in the history, `Reserve.0` in the id: a request id must survive a URL and a shell as it is.
    const requestId = `${exec.id}.${label.replace(/\[(\d+)\]/, '.$1')}.${attempt}`;
    this.platform.invoke(fn, event, { requestId, source: 'workflow', attempt }, (r) => {
      exec.running--;
      if (r.coldStart) exec.coldStarts++;
      if (r.outcome === OUTCOME.THROTTLED) exec.throttles++;
      exec.gbSeconds += ((r.billedMs + r.initBilledMs) / 1000) * (r.memoryMb / 1024);
      if (exec.status !== 'RUNNING') return;
      if (r.outcome === OUTCOME.OK) {
        this.#event(exec, 'TaskSucceeded', label, { coldStart: r.coldStart, ms: r.latencyMs });
        return done(true, r.value);
      }
      const error = `${r.outcome}${r.error ? `: ${r.error}` : ''}`;
      this.#event(exec, 'TaskFailed', label, error);
      const retryable = !retry?.retryOn || retry.retryOn.includes(r.errorType ?? r.outcome);
      if (retry && retryable && attempt < retry.maxAttempts) {
        const wait = retry.intervalMs * (retry.backoffRate ?? 2) ** (attempt - 1);
        exec.retries++;
        this.#event(exec, 'TaskRetry', label, { inMs: wait });
        return this.#later(wait, () => {
          if (exec.status === 'RUNNING') this.#task(exec, state, fn, event, retry, done, label, attempt + 1);
        });
      }
      done(false, null, error);
    });
  }

  /** Fan-out: one invocation per item, at most `maxConcurrency` at a time, results in item order. */
  #map(exec, name, s, after) {
    const items = exec.data[s.itemsKey] ?? [];
    const results = new Array(items.length);
    let next = 0;
    let finished = 0;
    let failed = null;
    let inFlight = 0;
    this.#event(exec, 'MapStarted', name, { items: items.length, maxConcurrency: s.maxConcurrency });
    if (items.length === 0) return after(true, []);
    // On a failure no new item starts, and the state fails only when the running items have
    // finished: a compensation that started earlier could run before a reservation it must undo.
    const settleFailure = () => {
      if (inFlight > 0) return;
      this.#event(exec, 'MapFailed', name, failed);
      after(false, null, `item ${failed.index}: ${failed.error}`);
    };
    const launch = () => {
      while (!failed && inFlight < s.maxConcurrency && next < items.length) {
        const i = next++;
        inFlight++;
        exec.transitions++; // each item enters its own task state, and is billed as a transition
        this.stats.transitions++;
        const event = { item: items[i], index: i, orderId: exec.data.orderId, executionId: exec.id };
        this.#task(exec, name, s.fn, event, s.retry, (ok, value, error) => {
          inFlight--;
          if (failed) return settleFailure();
          if (!ok) {
            failed = { index: i, error };
            return settleFailure();
          }
          results[i] = value;
          finished++;
          if (finished === items.length) {
            this.#event(exec, 'MapSucceeded', name);
            return after(true, results);
          }
          launch();
        }, `${name}[${i}]`);
      }
    };
    launch();
  }
}
