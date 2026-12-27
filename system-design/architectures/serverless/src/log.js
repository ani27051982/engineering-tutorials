/**
 * Structured logging: one JSON object per line, with a timestamp, a level,
 * a message and, for anything about one request, its request id. The
 * runtime writes one `REPORT` line per invocation (like the line a
 * serverless platform writes at the end of each invocation): request id,
 * function, instance, cold start, init and handler durations, billed
 * duration, memory size and memory used, and the outcome. A search for one
 * request id shows the gateway line, the invocation and every retry.
 *
 * `LogStore` keeps the most recent lines in memory, indexed by request id,
 * so `GET /logs/{requestId}` can answer without a log backend.
 * @module log
 *
 * @author Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';
import { systemClock } from './clock.js';

/** Accepted incoming ids: short, printable, no spaces or quotes. */
const SAFE_ID = /^[A-Za-z0-9._:-]{1,64}$/;

/**
 * Uses the caller's id header when it is well formed (so a request id made
 * at the edge is kept), otherwise makes a new one. A client cannot inject
 * newlines or huge values into the logs this way.
 * @param {string|string[]|undefined} header
 * @param {() => string} [make]
 * @returns {string}
 */
export function idFrom(header, make = randomUUID) {
  const value = Array.isArray(header) ? header[0] : header;
  return typeof value === 'string' && SAFE_ID.test(value) ? value : make();
}

/**
 * Ids that may be looked up. Longer than the ones a client may send, because
 * the platform makes ids from them (`exec-<id>.<step>.<attempt>`).
 */
const LOOKUP_ID = /^[A-Za-z0-9._:-]{1,128}$/;

/** @param {string} id @returns {boolean} */
export const isSafeId = (id) => typeof id === 'string' && LOOKUP_ID.test(id);

/**
 * @param {object} [options]
 * @param {(line: string) => void} [options.sink] where lines go (default: stdout)
 * @param {{now(): number}} [options.clock]
 * @param {object} [options.base] fields added to every line
 */
export function createLogger({ sink = (line) => process.stdout.write(line + '\n'), clock = systemClock, base = {} } = {}) {
  const write = (level, msg, fields = {}) => {
    sink(JSON.stringify({ ts: new Date(clock.now()).toISOString(), level, msg, ...base, ...fields }));
  };
  return {
    enabled: true,
    info: (msg, fields) => write('info', msg, fields),
    warn: (msg, fields) => write('warn', msg, fields),
    error: (msg, fields) => write('error', msg, fields),
    /** A logger that adds `fields` to every line. */
    child: (fields) => createLogger({ sink, clock, base: { ...base, ...fields } }),
  };
}

/** A logger that drops everything (the simulation and most tests). */
export const silentLogger = Object.freeze({ enabled: false, info() {}, warn() {}, error() {}, child: () => silentLogger });

/** Several sinks behind one function. */
export const teeSink = (...sinks) => (line) => {
  for (const s of sinks) s(line);
};

/**
 * The last `max` log lines, indexed by request id. Old lines fall out in
 * order; the index forgets them too.
 */
export class LogStore {
  /** @param {{max?: number}} [o] */
  constructor({ max = 50_000 } = {}) {
    this.max = max;
    this.lines = [];
    this.head = 0;
    this.byRequest = new Map();
    this.written = 0;
  }

  /** The sink to give createLogger. */
  get sink() {
    return (line) => this.add(line);
  }

  /** @param {string} line one JSON object */
  add(line) {
    let rid = null;
    const i = line.indexOf('"requestId":"');
    if (i >= 0) {
      const start = i + 13;
      rid = line.slice(start, line.indexOf('"', start));
    }
    const entry = { n: this.written++, line, rid };
    this.lines.push(entry);
    if (rid) {
      let list = this.byRequest.get(rid);
      if (!list) this.byRequest.set(rid, (list = []));
      list.push(entry);
    }
    if (this.lines.length - this.head > this.max) {
      const old = this.lines[this.head++];
      if (old.rid) {
        const list = this.byRequest.get(old.rid);
        if (list) {
          list.shift();
          if (list.length === 0) this.byRequest.delete(old.rid);
        }
      }
      if (this.head > 4096) {
        this.lines = this.lines.slice(this.head);
        this.head = 0;
      }
    }
  }

  /** @param {string} requestId @returns {object[]} parsed lines in write order */
  find(requestId) {
    return (this.byRequest.get(requestId) ?? []).map((e) => JSON.parse(e.line));
  }

  /** @returns {number} lines held */
  get size() {
    return this.lines.length - this.head;
  }
}
