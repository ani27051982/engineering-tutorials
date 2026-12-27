/**
 * A circuit breaker per server, as small as this lesson needs. The lesson about it is patterns/circuit-breaker.
 * Without it, every request to a dead server waits for its timeout and holds memory in the router meanwhile.
 * @module breaker
 *
 * @author Animesh Kumar Dubey
 */

/** Opens after some failures in a row, lets one probe through after a while, closes when it succeeds. */
export class Breaker {
  /** @param {{failures?: number, pauseMs?: number}} [o] */
  constructor({ failures = 5, pauseMs = 1000 } = {}) {
    this.limit = failures;
    this.pauseMs = pauseMs;
    this.failed = 0;
    this.openUntil = 0;
  }

  /** @param {number} now @returns {boolean} whether a call may go out; if the breaker was open, it is the probe */
  allows(now) {
    if (this.failed < this.limit) return true;
    if (now < this.openUntil) return false;
    this.openUntil = now + this.pauseMs; // the next probe only if this one says nothing
    return true;
  }

  /** @returns {boolean} */
  get open() {
    return this.failed >= this.limit;
  }

  /** The server has answered, with whatever status: it is alive. */
  answered() {
    this.failed = 0;
  }

  /** No answer. @param {number} now */
  silent(now) {
    this.failed++;
    if (this.failed >= this.limit) this.openUntil = now + this.pauseMs;
  }
}
