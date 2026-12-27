/**
 * Failure classification: the first decision a consumer makes when a
 * message fails, because each class needs a different route.
 *
 *   kind       example                                   route
 *   poison     bad schema, cannot parse                   DLQ at once (retrying cannot help)
 *   transient  downstream 503, overload, timeout          retry tiers 5 s -> 1 m -> 10 m, then DLQ
 *   semantic   out of stock, order already rejected        orders.rejected (a business outcome), no retry
 *   unknown    TypeError from a bug in our own code       DLQ at once, counted by the storm detector
 *
 * `stackHash` gives every failure a short fingerprint (error class, the
 * message with numbers and ids blanked out, and the names of the top stack
 * frames, never file paths or line numbers), so a DLQ of 40,000 entries
 * reads as "3 distinct problems" and the fingerprint is the same on every
 * machine and every deploy of the same code.
 * @module errors
 *
 * Author: Animesh Kumar Dubey
 */

import { hashKey } from './broker.js';

/** A message that can never succeed as it is (bad schema, unparseable). */
export class SchemaError extends Error {
  /** @param {string[]} problems */
  constructor(problems) {
    super(`schema: ${problems.join('; ')}`);
    this.name = 'SchemaError';
    this.problems = problems;
  }
}

/** A failure that may pass on a later attempt. */
export class TransientError extends Error {
  /** @param {string} message @param {string} code UNAVAILABLE | OVERLOADED | TIMEOUT */
  constructor(message, code = 'UNAVAILABLE') {
    super(message);
    this.name = 'TransientError';
    this.code = code;
  }
}

/** HTTP 503 from the downstream (down, or over its capacity). */
export class DownstreamUnavailableError extends TransientError {
  constructor(message = 'downstream answered 503', code = 'UNAVAILABLE') {
    super(message, code);
    this.name = 'DownstreamUnavailableError';
  }
}

/** The call took longer than the consumer's timeout (the effect may still happen). */
export class TimeoutError extends TransientError {
  constructor(ms) {
    super(`downstream call timed out after ${ms} ms`, 'TIMEOUT');
    this.name = 'TimeoutError';
  }
}

/** The downstream understood the request and said no: a business outcome. */
export class BusinessError extends Error {
  /** @param {string} code OUT_OF_STOCK | ORDER_REJECTED | ... @param {string} message */
  constructor(code, message) {
    super(message);
    this.name = 'BusinessError';
    this.code = code;
  }
}

/** The four kinds, in the order the README's routing table lists them. */
export const KINDS = Object.freeze(['poison', 'transient', 'semantic', 'unknown']);

/**
 * @param {unknown} err
 * @returns {'poison'|'transient'|'semantic'|'unknown'}
 */
export function classify(err) {
  if (err instanceof SchemaError) return 'poison';
  if (err instanceof TransientError) return 'transient';
  if (err instanceof BusinessError) return 'semantic';
  return 'unknown';
}

/** The class name used in metrics labels and the DLQ envelope. */
export const errorClass = (err) => (err && typeof err === 'object' && typeof err.name === 'string' ? err.name : 'Error');

/** Numbers, hex ids and quoted values blanked, so one bug gives one fingerprint. */
export function messageTemplate(message) {
  return String(message ?? '')
    .replace(/'[^']*'|"[^"]*"/g, '?')
    .replace(/\b(ord|msg|req|w)-[0-9a-z]+\b/gi, '$1-#')
    .replace(/\b0x[0-9a-f]+\b/gi, '#')
    .replace(/\d+/g, '#');
}

/**
 * Function names of the top `n` frames ("validate", "Processor.attempt"),
 * without paths, lines or columns, so the hash does not change between
 * machines or between two builds of the same code.
 * @param {string|undefined} stack
 * @param {number} [n]
 * @returns {string[]}
 */
export function topFrames(stack, n = 2) {
  const out = [];
  for (const line of String(stack ?? '').split('\n')) {
    const m = /^\s*at (?:async )?([^\s(]+) \(/.exec(line);
    if (m) out.push(m[1]);
    else if (/^\s*at /.test(line)) out.push('<anonymous>');
    if (out.length === n) break;
  }
  return out;
}

/**
 * Fingerprint of a failure: 8 hex digits. A schema error counts each kind of
 * problem once, so one producer bug has one fingerprint whether the order has
 * one bad item or five.
 * @param {Error} err
 * @returns {string}
 */
export function stackHash(err) {
  const template = err instanceof SchemaError ? `schema: ${[...new Set(err.problems.map(messageTemplate))].join('; ')}` : messageTemplate(err?.message);
  const basis = `${errorClass(err)}|${template}|${topFrames(err?.stack).join('>')}`;
  return hashKey(basis).toString(16).padStart(8, '0');
}
