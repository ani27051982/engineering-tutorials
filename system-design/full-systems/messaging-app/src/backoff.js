/**
 * Reconnect delays. When a gateway holding 500,000 phones dies, all of
 * them notice within a second. If each reconnects after a fixed delay,
 * they arrive at the surviving gateways in the same second, the handshake
 * budget (TLS, auth) is exceeded, most are refused, and they all retry
 * together again: a reconnect storm that can take down the next gateway.
 * Exponential backoff with full jitter spreads them over the window, so
 * the survivors accept them at their own pace.
 *
 *   fixed         base, every attempt (the storm)
 *   exponential   min(cap, base * 2^attempt) (synchronised waves)
 *   full-jitter   random in [0, min(cap, base * 2^attempt)]
 * @module backoff
 *
 * Author: Animesh Kumar Dubey
 */

export const POLICIES = ['fixed', 'exponential', 'full-jitter'];

/**
 * @param {'fixed'|'exponential'|'full-jitter'} policy
 * @param {number} attempt 0 for the first retry
 * @param {() => number} rand uniform [0, 1)
 * @param {{baseMs?: number, capMs?: number}} [o]
 * @returns {number} milliseconds to wait
 */
export function reconnectDelay(policy, attempt, rand, { baseMs = 1_000, capMs = 30_000 } = {}) {
  const exp = Math.min(capMs, baseMs * 2 ** attempt);
  if (policy === 'fixed') return baseMs;
  if (policy === 'exponential') return exp;
  if (policy === 'full-jitter') return Math.floor(rand() * exp);
  throw new RangeError(`unknown policy ${policy}`);
}
