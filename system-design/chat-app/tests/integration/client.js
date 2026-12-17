/**
 * Test helpers (not a test file: the Makefile only runs *.test.js): start
 * the real server on 127.0.0.1 with an OS-chosen port, call it with fetch,
 * and read its Server-Sent Events stream with node:http and SseParser.
 *
 * @author Animesh Kumar Dubey
 */
import http from 'node:http';
import { buildApp } from '../../src/index.js';
import { createServer, stopServer } from '../../src/service.js';
import { SseParser } from '../../src/sse.js';
import { START_MS } from '../../scripts/scenarios.js';
import { ManualClock } from '../../src/clock.js';
import { counterIds } from '../../src/errors.js';

/** Starts a server and returns the app, its clock and request helpers. */
export async function startServer() {
  const clock = new ManualClock(START_MS);
  const app = buildApp({ clock, groupIds: counterIds('g') });
  const server = createServer(app, { keepAliveMs: 0 });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const call = (user, method, path, body, { device, headers = {} } = {}) => fetch(`${base}${path}`, {
    method,
    headers: {
      ...(user ? { 'x-user-id': user } : {}),
      ...(device ? { 'x-device-id': device } : {}),
      ...(body !== undefined ? { 'content-type': 'application/json' } : {}),
      ...headers,
    },
    body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  });
  const json = async (...args) => {
    const r = await call(...args);
    return { status: r.status, body: await r.json() };
  };
  return { app, clock, base, call, json, close: () => stopServer(server, app) };
}

/**
 * Opens GET /events and resolves once the response headers arrive (by
 * then the server has registered the connection: it does so in the same
 * synchronous step that writes the headers).
 * @returns {Promise<{status: number, headers: object, next: (pred?: Function) => Promise<object>, events: object[], close: () => void}>}
 */
export function openEvents(base, user, { device = 'default', lastEventId } = {}) {
  return new Promise((resolve, reject) => {
    const headers = { 'x-user-id': user, 'x-device-id': device };
    if (lastEventId !== undefined) headers['last-event-id'] = String(lastEventId);
    const req = http.get(`${base}/events`, { headers }, (res) => {
      const parser = new SseParser();
      const events = [];
      const waiters = [];
      const settle = () => {
        for (const w of [...waiters]) {
          const i = events.findIndex(w.pred);
          if (i !== -1) {
            waiters.splice(waiters.indexOf(w), 1);
            clearTimeout(w.timer);
            w.resolve(events.splice(i, 1)[0]);
          }
        }
      };
      res.on('data', (chunk) => {
        events.push(...parser.push(chunk));
        settle();
      });
      res.on('error', () => {});
      resolve({
        status: res.statusCode,
        headers: res.headers,
        events,
        parser,
        /** Next event matching pred (default: any). The timeout only stops a broken test from hanging. */
        next(pred = () => true) {
          return new Promise((ok, fail) => {
            const w = { pred, resolve: ok, timer: setTimeout(() => fail(new Error('no matching event')), 5000) };
            waiters.push(w);
            settle();
          });
        },
        close: () => req.destroy(),
      });
    });
    req.on('error', (err) => {
      if (err.code !== 'ECONNRESET') reject(err);
    });
  });
}
