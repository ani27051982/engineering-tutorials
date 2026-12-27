/**
 * Errors. Downstream failures carry a `code` so the BFF can decide what to
 * do with them without parsing messages:
 *
 *   deadline       the call (or the request budget) ran out of time
 *   unavailable    503 or a network error: retryable for idempotent reads
 *   overloaded     our own concurrency limit refused the call (bulkhead)
 *   circuit_open   the circuit breaker is open: fail fast, do not call
 *   contract       the answer does not match the consumer contract
 *   bad_status     any other non-2xx answer
 *   not_found      the downstream says the thing does not exist
 *   key_reused     422: the Idempotency-Key was already used for another write
 *
 * `BffError` is what reaches the client: an HTTP status and a message.
 * @module errors
 *
 * @author Animesh Kumar Dubey
 */

/** A failed downstream call. */
export class DownstreamError extends Error {
  /**
   * @param {string} code one of the codes above
   * @param {string} message
   * @param {{status?: number, service?: string}} [extra]
   */
  constructor(code, message, { status, service } = {}) {
    super(message);
    this.name = 'DownstreamError';
    this.code = code;
    this.status = status;
    this.service = service;
  }

  /** Only transient failures are worth a retry; a timeout already used its time. */
  get retryable() {
    return this.code === 'unavailable';
  }

  /** Failures that count against a circuit breaker (not our own refusals, not a client's mistake). */
  get countsAsFailure() {
    return this.code === 'deadline' || this.code === 'unavailable' || this.code === 'bad_status' || this.code === 'contract';
  }
}

/** An error answered to the client with an HTTP status. */
export class BffError extends Error {
  /** @param {number} status @param {string} message @param {string} [code] */
  constructor(status, message, code = 'error') {
    super(message);
    this.name = 'BffError';
    this.status = status;
    this.code = code;
  }
}

/** An error raised by a fake downstream service (turned into its HTTP status). */
export class ServiceError extends Error {
  /** @param {number} status @param {string} message */
  constructor(status, message) {
    super(message);
    this.name = 'ServiceError';
    this.status = status;
  }
}

/**
 * Maps a failure of a CRITICAL section to what the client sees: 504 when
 * time ran out, 503 when we refused to call (limit or open breaker), 404
 * when the thing does not exist, 422 when the client reused an
 * Idempotency-Key for another write, 502 for everything else.
 * @param {string} section
 * @param {unknown} err
 * @returns {BffError}
 */
export function toBffError(section, err) {
  if (err instanceof BffError) return err;
  const code = err?.code ?? 'error';
  if (code === 'not_found') return new BffError(404, `${section}: not found`, code);
  if (code === 'key_reused') return new BffError(422, `${section}: this Idempotency-Key was already used for a different request`, code);
  if (code === 'deadline') return new BffError(504, `${section}: ${err.message}`, code);
  if (code === 'overloaded' || code === 'circuit_open') return new BffError(503, `${section}: ${err.message}`, code);
  return new BffError(502, `${section}: ${err?.message ?? String(err)}`, code);
}
