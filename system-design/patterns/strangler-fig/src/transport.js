/**
 * How the facade reaches a backend. Both kinds have one method,
 * `send(req, {timeoutMs}) -> {status, headers, body}`, and throw a
 * BackendError ('timeout' or 'unavailable') when no answer comes:
 *
 *   LocalBackend   calls an app object on a (virtual) clock, with a
 *                  modelled latency and injected faults: the simulation
 *                  and most tests
 *   HttpBackend    real HTTP to a server on loopback, through a keep-alive
 *                  http.Agent: `make run` and the integration tests
 * @module transport
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';

export class BackendError extends Error {
  /** @param {'timeout'|'unavailable'} code @param {string} message */
  constructor(code, message) {
    super(message);
    this.name = 'BackendError';
    this.code = code;
  }
}

/**
 * Resolves with `promise` or rejects with a timeout after `ms` on `timers`.
 * @template T
 * @param {Promise<T>} promise @param {number} ms @param {object} timers @param {string} what
 * @param {() => void} [onTimeout]
 * @returns {Promise<T>}
 */
export function withTimeout(promise, ms, timers, what, onTimeout) {
  if (!(ms > 0 && ms < Infinity)) return promise;
  return new Promise((resolve, reject) => {
    const h = timers.setTimeout(() => {
      onTimeout?.();
      reject(new BackendError('timeout', `${what}: no answer within ${ms} ms`));
    }, ms);
    promise.then(
      (v) => {
        timers.clearTimeout(h);
        resolve(v);
      },
      (e) => {
        timers.clearTimeout(h);
        reject(e);
      },
    );
  });
}

/** An in-process backend on a clock. */
export class LocalBackend {
  /**
   * @param {object} o
   * @param {{handle(req: object): Promise<object>, name?: string}} o.app
   * @param {object} o.timers
   * @param {(req: object) => number} [o.latency] ms before the app answers
   * @param {(req: object) => null|'unavailable'|'hang'} [o.fault]
   * @param {string} [o.name]
   */
  constructor({ app, timers, latency = () => 1, fault = () => null, name = app.name ?? 'backend' }) {
    Object.assign(this, { app, timers, latency, fault, name });
    this.sent = 0;
  }

  async send(req, { timeoutMs = Infinity } = {}) {
    this.sent++;
    const work = (async () => {
      await this.timers.sleep(this.latency(req));
      const f = this.fault(req);
      if (f === 'unavailable') throw new BackendError('unavailable', `${this.name}: connection refused`);
      if (f === 'hang') await new Promise(() => {});
      return this.app.handle(req);
    })();
    work.catch(() => {});
    return withTimeout(work, timeoutMs, this.timers, this.name);
  }
}

/**
 * Headers that belong to one connection, not to the request: the client's
 * must not travel on to the backend (this call has its own connection and
 * sets its own length).
 */
const HOP_BY_HOP = ['host', 'connection', 'content-length', 'transfer-encoding', 'trailer', 'te', 'upgrade', 'keep-alive', 'proxy-connection', 'expect'];

/** A backend over HTTP with a keep-alive connection pool. */
export class HttpBackend {
  /**
   * @param {string} baseUrl like http://127.0.0.1:41234
   * @param {{maxSockets?: number, name?: string}} [o]
   */
  constructor(baseUrl, { maxSockets = 64, name = baseUrl } = {}) {
    const u = new URL(baseUrl);
    this.host = u.hostname;
    this.port = Number(u.port);
    this.name = name;
    this.agent = new http.Agent({ keepAlive: true, maxSockets, maxFreeSockets: 16 });
    this.opened = 0;
    const create = this.agent.createConnection.bind(this.agent);
    this.agent.createConnection = (...args) => {
      this.opened++;
      return create(...args);
    };
    this.sent = 0;
  }

  /**
   * @param {{method: string, path: string, headers?: object, body?: any}} req
   * @param {{timeoutMs?: number}} [o]
   */
  send(req, { timeoutMs = 2000 } = {}) {
    this.sent++;
    const payload = req.body === undefined ? null : Buffer.from(JSON.stringify(req.body));
    const headers = { ...(req.headers ?? {}) };
    for (const h of HOP_BY_HOP) delete headers[h];
    if (payload) {
      headers['content-type'] = 'application/json';
      headers['content-length'] = String(payload.length);
    }
    return new Promise((resolve, reject) => {
      let done = false;
      const r = http.request({ host: this.host, port: this.port, method: req.method, path: req.path, headers, agent: this.agent }, (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          if (done) return;
          done = true;
          clearTimeout(timer);
          const text = Buffer.concat(chunks).toString('utf8');
          let body = text;
          try {
            body = text === '' ? null : JSON.parse(text);
          } catch {
            // not JSON: keep the text
          }
          resolve({ status: res.statusCode, headers: res.headers, body });
        });
        res.on('error', fail);
      });
      const timer = setTimeout(() => {
        if (done) return;
        done = true;
        r.destroy();
        reject(new BackendError('timeout', `${this.name}: no answer within ${timeoutMs} ms`));
      }, timeoutMs);
      function fail(err) {
        if (done) return;
        done = true;
        clearTimeout(timer);
        reject(new BackendError('unavailable', `${req.method} ${req.path}: ${err.code ?? err.message}`));
      }
      r.on('error', fail);
      r.end(payload ?? undefined);
    });
  }

  /** @returns {{sockets: number, free: number, opened: number}} */
  poolStats() {
    const count = (m) => Object.values(m).reduce((t, l) => t + l.length, 0);
    return { sockets: count(this.agent.sockets), free: count(this.agent.freeSockets), opened: this.opened };
  }

  close() {
    this.agent.destroy();
  }
}
