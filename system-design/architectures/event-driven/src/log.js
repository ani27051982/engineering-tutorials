/**
 * Structured logging: one JSON object per line, with a timestamp, a level,
 * a message, the service and (for anything about a business flow) the
 * correlation id and the causation id. A search for one correlation id
 * shows every event of one order on every service, which is how
 * `tracing.js` rebuilds the flow from logs alone.
 *
 * `LogStore` keeps the most recent lines in memory, indexed by correlation
 * id, so `GET /flows/{correlationId}` can answer without a log backend. In
 * production the same lines go to a log pipeline and the same search runs
 * there.
 * @module log
 *
 * @author Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';
import { systemClock } from './clock.js';

/** Accepted incoming ids: short, printable, no spaces or quotes. */
const SAFE_ID = /^[A-Za-z0-9._:-]{1,64}$/;

/**
 * Uses the caller's id header when it is well formed (so a flow started at
 * the edge keeps its id), otherwise makes a new one. A client cannot inject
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
 * The last `max` log lines, as the strings that were written, indexed by
 * correlation id. Old lines fall out in order; the index forgets them too.
 */
export class LogStore {
  /** @param {{max?: number}} [o] */
  constructor({ max = 50_000 } = {}) {
    this.max = max;
    this.lines = [];
    this.head = 0;
    this.byCorrelation = new Map();
    this.written = 0;
  }

  /** The sink to give createLogger. */
  get sink() {
    return (line) => this.add(line);
  }

  /** @param {string} line one JSON object */
  add(line) {
    let cid = null;
    const i = line.indexOf('"correlationId":"');
    if (i >= 0) {
      const start = i + 17;
      cid = line.slice(start, line.indexOf('"', start));
    }
    const entry = { n: this.written++, line, cid };
    this.lines.push(entry);
    if (cid) {
      let list = this.byCorrelation.get(cid);
      if (!list) this.byCorrelation.set(cid, (list = []));
      list.push(entry);
    }
    if (this.lines.length - this.head > this.max) {
      const old = this.lines[this.head++];
      if (old.cid) {
        const list = this.byCorrelation.get(old.cid);
        if (list) {
          list.shift();
          if (list.length === 0) this.byCorrelation.delete(old.cid);
        }
      }
      if (this.head > 4096) {
        this.lines = this.lines.slice(this.head);
        this.head = 0;
      }
    }
  }

  /** @param {string} correlationId @returns {string[]} lines in write order */
  find(correlationId) {
    return (this.byCorrelation.get(correlationId) ?? []).map((e) => e.line);
  }

  /** @returns {number} lines held */
  get size() {
    return this.lines.length - this.head;
  }
}
