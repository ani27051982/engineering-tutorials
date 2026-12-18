/**
 * Structured logging: one JSON object per line with a timestamp, a level,
 * a message and the fields that tie a line to a request and a message:
 * `requestId` (from the X-Request-Id header of the POST that produced the
 * message, carried in the message headers through every retry tier, the
 * DLQ envelope and a redrive), `messageId`, `key`, topic, partition and
 * offset. A search for one request id shows the whole life of a message,
 * including the attempt that dead-lettered it and the replay that fixed it.
 * @module log
 *
 * Author: Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';
import { systemClock } from './clock.js';

/** Accepted incoming ids: short, printable, no spaces or quotes. */
const SAFE_ID = /^[A-Za-z0-9._:-]{1,64}$/;

/**
 * Uses the caller's id header when it is well formed, otherwise makes a
 * new one, so a client cannot inject newlines or huge values into logs.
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
 * @param {{now(): number}} [options.clock] wall clock for `ts`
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

/** Collects lines in memory (tests, and `GET /logs` style debugging). */
export class MemorySink {
  /** @param {number} [max] lines kept */
  constructor(max = 10_000) {
    this.max = max;
    this.lines = [];
  }

  /** The sink function to give createLogger. */
  get sink() {
    return (line) => {
      this.lines.push(line);
      if (this.lines.length > this.max) this.lines.splice(0, this.lines.length - this.max);
    };
  }

  /** @returns {object[]} parsed lines */
  parsed() {
    return this.lines.map((l) => JSON.parse(l));
  }
}
