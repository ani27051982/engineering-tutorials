/**
 * The front door, in this order: request id, login, limit, body, deadline, router. Cheap checks come first, and the
 * body is not even read for somebody who is not signed in or has sent too much already. The lesson about gateways is
 * patterns/api-gateway.
 *
 * The customer is the one in the signed login. No header, path or field of a body can say something else.
 * @module gateway
 *
 * @author Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';
import { Refused } from './errors.js';
import { checkLogin } from './keys.js';
import { Limiter, PLANS } from './limiter.js';

/** What a request may take in all, and how long its body may be. */
export const REQUEST_LIMITS = Object.freeze({ timeoutMs: 2000, bodyBytes: 16_384 });

/** A well-formed id is kept, anything else is replaced: a client must not write its own lines into the log. */
const requestId = (header) => (/^[A-Za-z0-9._:-]{1,64}$/.test(header ?? '') ? header : randomUUID());

/** Reads a body and stops at the limit, whatever the client has announced. @param {AsyncIterable<Buffer>} stream @param {number} max */
export async function readBody(stream, max) {
  const chunks = [];
  let size = 0;
  try {
    for await (const chunk of stream) {
      size += chunk.length;
      if (size > max) throw new Refused(413, 'too_large', `a body may have ${max} bytes`);
      chunks.push(chunk);
    }
  } catch (err) {
    // A client that hangs up in the middle is no error of ours, and must not look like one in the numbers.
    throw err instanceof Refused ? err : new Refused(400, 'aborted', 'the body broke off');
  }
  return Buffer.concat(chunks).toString('utf8');
}

/** Handles requests of customers. */
export class Gateway {
  /**
   * @param {object} o
   * @param {import('./router.js').Router} o.router
   * @param {string} o.loginKey
   * @param {object} o.timers
   * @param {import('./usage.js').UsageMeter} o.meter
   * @param {import('./metrics.js').Metrics} o.metrics
   * @param {(msg: string, fields: object) => void} [o.log]
   * @param {object} [o.plans] limits per plan
   * @param {number} [o.timeoutMs]
   */
  constructor({ router, loginKey, timers, meter, metrics, log = () => {}, plans = PLANS, timeoutMs = REQUEST_LIMITS.timeoutMs }) {
    Object.assign(this, { router, loginKey, timers, meter, metrics, log, plans, timeoutMs });
    this.limiter = new Limiter();
  }

  /**
   * @param {{method: string, path: string, query?: string, headers: Record<string, string|undefined>, body: AsyncIterable<Buffer>|string}} r
   * @returns {Promise<{status: number, headers: object, body: object}>}
   */
  async handle(r) {
    const began = this.timers.now();
    const id = requestId(r.headers['x-request-id']);
    const seen = { tenant: 'none', server: 'none' };
    let out;
    try {
      const { status, body, server } = await this.#serve(r, id, began, seen);
      seen.server = server;
      out = { status, body, headers: {} };
    } catch (err) {
      const refused = err instanceof Refused ? err : new Refused(500, 'internal', 'something went wrong here');
      if (refused !== err) this.log('error', { requestId: id, error: err.message });
      seen.server = refused.server ?? 'none';
      seen.reason = refused.code;
      const { retryAfter } = refused.more;
      out = { status: refused.status, body: { error: refused.code, message: refused.message }, headers: retryAfter ? { 'retry-after': String(retryAfter) } : {} };
    }
    // Before the answer leaves, so that whoever has the answer also finds it in the numbers.
    const ms = this.timers.now() - began;
    this.metrics.count('gateway_requests_total', 'Answers by server, status and reason.', { server: seen.server, status: out.status, reason: seen.reason ?? 'none' });
    this.metrics.time('gateway_request_seconds', 'Time from the first byte to the answer.', {}, ms / 1000);
    this.log('request', { requestId: id, tenant: seen.tenant, server: seen.server, method: r.method, path: r.path, status: out.status, reason: seen.reason, ms });
    out.headers['x-request-id'] = id;
    return out;
  }

  /** Reads the body, but no longer than a request may take: whoever sends a byte a second must not hold a connection for minutes. */
  #body(stream, deadline) {
    const read = readBody(stream, REQUEST_LIMITS.bodyBytes);
    let cancel;
    const late = new Promise((_, reject) => {
      cancel = this.timers.after(deadline - this.timers.now(), () => reject(new Refused(408, 'slow_body', 'the body did not arrive in time')));
    });
    return Promise.race([read, late]).finally(cancel); // the race also takes the error of a body that breaks off after that
  }

  async #serve(r, id, now, seen) {
    const { sub } = checkLogin(this.loginKey, r.headers.authorization, { aud: 'customer', now });
    seen.tenant = sub;
    const entry = await this.router.tenant(sub);
    const limit = this.plans[entry.plan][this.router.onOwnServer(entry) ? 'own' : 'shared'];
    const wait = this.limiter.take(sub, limit, now);
    if (wait > 0) {
      for (const unit of entry.units) this.meter.refused(unit, now, 1 / entry.units.length);
      throw new Refused(429, 'rate_limit', `your plan allows ${limit.rate} requests a second here`, { retryAfter: Math.ceil(wait / 1000) });
    }
    const deadline = now + this.timeoutMs;
    const body = typeof r.body === 'string' ? r.body : await this.#body(r.body, deadline);
    const key = r.headers['idempotency-key'];
    if (key !== undefined && !/^[\w-]{1,64}$/.test(key)) throw new Refused(400, 'bad_request', 'Idempotency-Key must be 1 to 64 letters, digits, - or _');
    // Built from what was checked. Nothing else from the client goes any further.
    return this.router.forward({
      tenant: sub, method: r.method, path: r.path, query: r.query ?? '', body, idempotencyKey: key, requestId: id, deadline,
    });
  }
}
