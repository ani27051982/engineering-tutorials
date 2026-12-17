/**
 * Errors with an HTTP status. Anything else that escapes a handler is a
 * 500 and is logged with its stack.
 * @module errors
 *
 * @author Animesh Kumar Dubey
 */

/** A client or server error that maps to one HTTP status. */
export class HttpError extends Error {
  /** @param {number} status @param {string} message @param {object} [headers] */
  constructor(status, message, headers = {}) {
    super(message);
    this.name = 'HttpError';
    this.status = status;
    this.headers = headers;
  }
}

/** A write refused because the store is in its read-only cutover window. */
export class ReadOnlyError extends HttpError {
  constructor(store) {
    super(503, `${store} is read-only during cutover`, { 'Retry-After': '1' });
    this.name = 'ReadOnlyError';
  }
}

/** The answer object every backend returns: status, headers, body (a JSON value). */
export const response = (status, body, headers = {}) => ({ status, headers, body });
