/**
 * Structured logging: one JSON object per line with a timestamp, a level, a
 * message, a request id and a few metadata fields.
 *
 * A messenger's logs are a privacy problem before they are a debugging aid.
 * The server never has plaintext, but it does hold ciphertext, media keys
 * inside ciphertext, auth tokens and pre-keys, and a log line that copies a
 * request body would keep all of that for months in a log store with wide
 * access. So this logger takes an ALLOW-LIST of field names: anything else
 * is dropped (and counted), whatever its value. A test runs a whole send,
 * receive, group, media and receipt flow through the HTTP API and checks
 * that no captured line holds a plaintext, a ciphertext body, a token or a
 * key.
 * @module log
 *
 * Author: Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';
import { systemClock } from './clock.js';

/** Accepted incoming ids: short, printable, no spaces or quotes. */
const SAFE_ID = /^[A-Za-z0-9._:-]{1,64}$/;

/**
 * The only fields a log line may carry besides ts, level and msg. Metadata
 * only: ids, counts, sizes, timings, statuses. No body, text, key or token.
 */
export const ALLOWED_FIELDS = new Set([
  'service', 'requestId', 'method', 'route', 'status', 'ms', 'error',
  'userId', 'deviceId', 'conversationId', 'seq', 'clientMsgId', 'type', 'recipients', 'deduped', 'bytes',
  'gateway', 'epoch', 'count', 'reason', 'url', 'shards', 'gateways', 'blobId', 'groupId', 'members', 'removed', 'added',
]);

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

/** Keeps allowed fields with short scalar values; returns [kept, droppedCount]. */
export function scrub(fields) {
  const out = {};
  let dropped = 0;
  for (const [k, v] of Object.entries(fields ?? {})) {
    const scalar = typeof v === 'number' || typeof v === 'boolean' || v === null || (typeof v === 'string' && v.length <= 128);
    if (ALLOWED_FIELDS.has(k) && scalar) out[k] = v;
    else dropped++;
  }
  return [out, dropped];
}

/**
 * @param {object} [options]
 * @param {(line: string) => void} [options.sink] where lines go (default: stdout)
 * @param {{now(): number}} [options.clock] wall clock for `ts`
 * @param {object} [options.base] fields added to every line (scrubbed too)
 */
export function createLogger({ sink = (line) => process.stdout.write(line + '\n'), clock = systemClock, base = {} } = {}) {
  const stats = { lines: 0, droppedFields: 0 };
  const [cleanBase] = scrub(base);
  const write = (level, msg, fields = {}) => {
    const [kept, dropped] = scrub(fields);
    stats.lines++;
    stats.droppedFields += dropped;
    sink(JSON.stringify({ ts: new Date(clock.now()).toISOString(), level, msg, ...cleanBase, ...kept, ...(dropped ? { droppedFields: dropped } : {}) }));
  };
  return {
    enabled: true,
    stats,
    info: (msg, fields) => write('info', msg, fields),
    warn: (msg, fields) => write('warn', msg, fields),
    error: (msg, fields) => write('error', msg, fields),
    /** A logger that adds `fields` to every line. */
    child: (fields) => createLogger({ sink, clock, base: { ...cleanBase, ...fields } }),
  };
}

/** A logger that drops everything (the simulation and most tests). */
export const silentLogger = Object.freeze({ enabled: false, stats: { lines: 0, droppedFields: 0 }, info() {}, warn() {}, error() {}, child: () => silentLogger });

/** Collects lines in memory (tests). */
export class MemorySink {
  /** @param {number} [max] lines kept */
  constructor(max = 100_000) {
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
