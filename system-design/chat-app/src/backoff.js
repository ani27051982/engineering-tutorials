/**
 * Reconnect and retry delays: capped exponential backoff, with or without
 * jitter.
 *
 * Without jitter every client that lost its connection at the same moment
 * (a gateway restart drops 100,000 at once) computes the same delay and
 * comes back at the same moment: the surviving gateways see a wall of TLS
 * handshakes, resume reads and presence subscriptions, reject some, and
 * the rejected clients all retry together again. Full jitter (a uniform
 * random delay between 0 and the backoff) turns that wall into a ramp.
 * See "Exponential Backoff And Jitter" on the AWS Architecture Blog.
 * @module backoff
 *
 * @author Animesh Kumar Dubey
 */

/** Defaults used by clients in this lesson. */
export const RECONNECT = Object.freeze({ baseMs: 2000, capMs: 30_000 });

/**
 * @param {number} attempt 0 for the first try after the failure
 * @param {object} [options]
 * @param {number} [options.baseMs]
 * @param {number} [options.capMs]
 * @param {'none'|'full'|'equal'} [options.jitter='full']
 * @param {() => number} [rand] uniform in [0, 1)
 * @returns {number} delay in ms
 */
export function backoffDelay(attempt, { baseMs = RECONNECT.baseMs, capMs = RECONNECT.capMs, jitter = 'full' } = {}, rand = Math.random) {
  if (!Number.isInteger(attempt) || attempt < 0) throw new RangeError('attempt must be a non-negative integer');
  const ceiling = Math.min(capMs, baseMs * 2 ** attempt);
  if (jitter === 'none') return ceiling;
  if (jitter === 'equal') return ceiling / 2 + rand() * (ceiling / 2);
  if (jitter === 'full') return rand() * ceiling;
  throw new RangeError(`unknown jitter mode ${jitter}`);
}
