/**
 * The ways in which a call can end without an answer. The difference between "nothing was done" and "nobody knows"
 * decides whether a write may be sent again, so it is part of every error here.
 * @module errors
 *
 * @author Animesh Kumar Dubey
 */

/** An answer that is not a success. `nothingDone` is a promise by whoever refused: no row has changed. */
export class Refused extends Error {
  /**
   * @param {number} status HTTP status
   * @param {string} code a fixed word for programs
   * @param {string} message one sentence for people; never holds another customer's data
   * @param {object} [more] further fields of the answer, for example `movedTo` or `retryAfter`
   */
  constructor(status, code, message, more = {}) {
    super(message);
    this.status = status;
    this.code = code;
    this.more = more;
    this.nothingDone = true;
  }
}

/** The server was never reached: no connection. Nothing was done. */
export class NotReached extends Error {
  /** @param {string} server */
  constructor(server) {
    super(`${server} does not take connections`);
    this.nothingDone = true;
  }
}

/** The connection broke, or the time was up, after the request had left. Nobody knows what was done. */
export class Broken extends Error {
  /** @param {string} server @param {string} why */
  constructor(server, why) {
    super(`${server}: ${why}`);
    this.nothingDone = false;
    this.timedOut = why === 'timeout';
  }
}
