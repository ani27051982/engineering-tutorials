/**
 * How a BFF reaches a downstream service. One interface, two transports:
 *
 *   request(service, op, args, {signal}) -> Promise<{body, bytes}>
 *
 * - `HttpTransport`: real HTTP over node:http with one keep-alive Agent per
 *   downstream (connection pooling: a bounded number of sockets reused for
 *   many requests, instead of a TCP and maybe TLS handshake per call).
 * - `LocalTransport`: calls the service object in process. With a timers
 *   object and a latency model it becomes the simulated network of the
 *   tests and the load simulation: half a round trip out, a FIFO queue for
 *   one of the service's workers, the service time, half a round trip and
 *   the transfer time back. Aborting the caller does NOT stop the work on
 *   the server (as in real life); it only stops waiting for it.
 * @module transport
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { DownstreamError, ServiceError } from './errors.js';
import { OPS } from './services.js';

/** Maps an HTTP status from a downstream to a DownstreamError code. */
export function codeForStatus(status) {
  if (status === 404) return 'not_found';
  if (status === 422) return 'key_reused';
  if (status === 503 || status === 502 || status === 504 || status === 429) return 'unavailable';
  return 'bad_status';
}

/**
 * In-process transport, optionally with a simulated network and servers.
 */
export class LocalTransport {
  /**
   * @param {object} options
   * @param {Record<string, {handle: Function}>} options.services
   * @param {object} [options.timers] needed when latency or link is set
   * @param {(service: string, op: string, args: object) => number} [options.latency] service time in ms
   * @param {(service: string, op: string, args: object) => string|null} [options.fault] 'unavailable' to fail the call
   * @param {Record<string, number>} [options.workers] parallel workers per service (default unlimited)
   * @param {{rttMs: number, bytesPerMs: number, headerBytes?: number}} [options.link] the network between caller and services
   */
  constructor({ services, timers, latency, fault, workers = {}, link = null }) {
    Object.assign(this, { services, timers, latency, fault, workers, link });
    this.busy = new Map();
    this.waiting = new Map();
    this.stats = { calls: 0, keys: 0, bytes: 0, byService: {} };
    this.peakQueue = {};
  }

  /** Records a call per service and op (for "downstream calls per screen"). */
  #count(service, op, args) {
    this.stats.calls++;
    const s = (this.stats.byService[service] ??= { calls: 0, keys: 0, ops: {} });
    s.calls++;
    s.ops[op] = (s.ops[op] ?? 0) + 1;
    const spec = OPS[service]?.[op];
    const keys = spec?.batch ? (args?.[spec.batch]?.length ?? 0) : 1;
    s.keys += keys;
    this.stats.keys += keys;
  }

  #execute(service, op, args) {
    const fault = this.fault?.(service, op, args);
    if (fault) throw new DownstreamError(fault, `${service}.${op}: injected ${fault}`, { service, status: 503 });
    try {
      // A JSON round trip: the caller gets its own copy, exactly what the wire would carry.
      const text = JSON.stringify(this.services[service].handle(op, args));
      return { body: JSON.parse(text), bytes: Buffer.byteLength(text) };
    } catch (err) {
      if (err instanceof ServiceError) throw new DownstreamError(codeForStatus(err.status), `${service}.${op}: ${err.message}`, { service, status: err.status });
      throw err;
    }
  }

  /**
   * @param {string} service @param {string} op @param {object} args
   * @param {{signal?: AbortSignal, link?: object}} [options] `link` overrides the transport's
   *   network for this call (the simulation's devices share one set of servers)
   * @returns {Promise<{body: object, bytes: number}>}
   */
  request(service, op, args, { signal, link = this.link } = {}) {
    if (!this.services[service]) return Promise.reject(new DownstreamError('bad_status', `unknown service ${service}`, { service }));
    this.#count(service, op, args);
    if (!this.timers || (!this.latency && !link)) {
      return new Promise((resolve, reject) => {
        try {
          const r = this.#execute(service, op, args);
          this.stats.bytes += r.bytes;
          resolve(r);
        } catch (err) {
          reject(err);
        }
      });
    }
    const { timers } = this;
    const half = (link?.rttMs ?? 0) / 2;
    return new Promise((resolve, reject) => {
      let settled = false;
      const finish = (fn) => {
        if (!settled) {
          settled = true;
          fn();
        }
      };
      signal?.addEventListener('abort', () => finish(() => reject(new DownstreamError('deadline', `${service}.${op}: aborted by the caller`, { service }))), { once: true });
      const serve = () => {
        let result;
        let error;
        try {
          result = this.#execute(service, op, args);
        } catch (err) {
          error = err;
        }
        const work = Math.max(0, this.latency ? this.latency(service, op, args) : 0);
        timers.setTimeout(() => {
          this.#release(service);
          const back = half + (result && link ? (result.bytes + (link.headerBytes ?? 0)) / link.bytesPerMs : 0);
          timers.setTimeout(() => finish(() => {
            if (error) reject(error);
            else {
              this.stats.bytes += result.bytes;
              resolve(result);
            }
          }), back);
        }, work);
      };
      timers.setTimeout(() => this.#acquire(service, serve), half);
    });
  }

  #acquire(service, fn) {
    const limit = this.workers[service] ?? Infinity;
    const busy = this.busy.get(service) ?? 0;
    if (busy < limit) {
      this.busy.set(service, busy + 1);
      fn();
      return;
    }
    const q = this.waiting.get(service) ?? [];
    q.push(fn);
    this.waiting.set(service, q);
    this.peakQueue[service] = Math.max(this.peakQueue[service] ?? 0, q.length);
  }

  #release(service) {
    const next = this.waiting.get(service)?.shift();
    if (next) next();
    else this.busy.set(service, (this.busy.get(service) ?? 1) - 1);
  }

  /** @param {string} service @returns {number} calls waiting for a worker */
  queued(service) {
    return this.waiting.get(service)?.length ?? 0;
  }
}

/**
 * Builds the path and query (or JSON body) of an operation.
 * @returns {{method: string, path: string, body: string|null}}
 */
export function encodeRequest(service, op, args) {
  const spec = OPS[service]?.[op];
  if (!spec) throw new DownstreamError('bad_status', `unknown operation ${service}.${op}`, { service });
  if (spec.method === 'POST') return { method: 'POST', path: spec.path, body: JSON.stringify(args) };
  const q = new URLSearchParams();
  for (const name of Object.keys(spec.params)) {
    const v = args?.[name];
    if (v === undefined || v === null) continue;
    q.set(name, Array.isArray(v) ? v.join(',') : String(v));
  }
  const qs = q.toString();
  return { method: 'GET', path: qs ? `${spec.path}?${qs}` : spec.path, body: null };
}

/**
 * Real HTTP with a pooled keep-alive Agent per downstream.
 */
export class HttpTransport {
  /**
   * @param {Record<string, string>} baseUrls service -> base URL (e.g. http://127.0.0.1:18108/svc/catalog)
   * @param {{maxSockets?: number, maxFreeSockets?: number, keepAlive?: boolean, headers?: object}} [options]
   */
  constructor(baseUrls, { maxSockets = 64, maxFreeSockets = 16, keepAlive = true, headers = {} } = {}) {
    this.baseUrls = baseUrls;
    this.headers = headers;
    this.agents = {};
    this.connectionsOpened = {};
    for (const service of Object.keys(baseUrls)) {
      const agent = new http.Agent({ keepAlive, maxSockets, maxFreeSockets, keepAliveMsecs: 1000 });
      const create = agent.createConnection.bind(agent);
      this.connectionsOpened[service] = 0;
      agent.createConnection = (...a) => {
        this.connectionsOpened[service]++;
        return create(...a);
      };
      this.agents[service] = agent;
    }
  }

  /**
   * @param {string} service @param {string} op @param {object} args
   * @param {{signal?: AbortSignal, headers?: object}} [options]
   * @returns {Promise<{body: object, bytes: number}>}
   */
  request(service, op, args, { signal, headers = {} } = {}) {
    const base = this.baseUrls[service];
    if (!base) return Promise.reject(new DownstreamError('bad_status', `no URL for ${service}`, { service }));
    const { method, path, body } = encodeRequest(service, op, args);
    const url = new URL(base + path);
    return new Promise((resolve, reject) => {
      const req = http.request(url, {
        method,
        agent: this.agents[service],
        signal,
        headers: { accept: 'application/json', ...this.headers, ...headers, ...(body ? { 'content-type': 'application/json', 'content-length': Buffer.byteLength(body) } : {}) },
      }, (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('error', (err) => reject(new DownstreamError('unavailable', `${service}.${op}: ${err.message}`, { service })));
        res.on('end', () => {
          const raw = Buffer.concat(chunks);
          if (res.statusCode < 200 || res.statusCode > 299) {
            reject(new DownstreamError(codeForStatus(res.statusCode), `${service}.${op}: HTTP ${res.statusCode}`, { service, status: res.statusCode }));
            return;
          }
          try {
            resolve({ body: JSON.parse(raw.toString('utf8')), bytes: raw.length });
          } catch {
            reject(new DownstreamError('contract', `${service}.${op}: answer is not JSON`, { service }));
          }
        });
      });
      req.on('error', (err) => {
        if (err.name === 'AbortError') reject(new DownstreamError('deadline', `${service}.${op}: aborted`, { service }));
        else reject(new DownstreamError('unavailable', `${service}.${op}: ${err.code ?? err.message}`, { service }));
      });
      req.end(body ?? undefined);
    });
  }

  /** Closes every pooled socket. */
  close() {
    for (const a of Object.values(this.agents)) a.destroy();
  }

  /** @returns {Record<string, {sockets: number, free: number, opened: number}>} pool state per downstream */
  poolStats() {
    const count = (o) => Object.values(o).reduce((t, l) => t + l.length, 0);
    return Object.fromEntries(Object.entries(this.agents).map(([s, a]) => [s, { sockets: count(a.sockets), free: count(a.freeSockets), opened: this.connectionsOpened[s] }]));
  }
}
