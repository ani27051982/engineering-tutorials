/**
 * The HTTP servers around the parts: the public door for customers, the internal door of each application server, and
 * the admin door. Three ports, so that a firewall can tell them apart.
 * @module http
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { readBody } from './gateway.js';
import { answerOf } from './net.js';

/** Bytes for one message between our own parts: a page of 500 rows fits, a mistake does not. */
const INTERNAL_BYTES = 4_000_000;

function send(res, { status, headers = {}, body, type = 'application/json; charset=utf-8' }) {
  const text = typeof body === 'string' ? body : JSON.stringify(body);
  res.writeHead(status, { 'content-type': type, 'content-length': Buffer.byteLength(text), 'cache-control': 'no-store', ...headers });
  res.end(text);
}

/**
 * A server that keeps idle connections for a minute. With Node's five seconds it closes them before the balancer in
 * front does, and a request that is sent in the same moment is lost.
 */
function door(handler) {
  const server = http.createServer(handler);
  server.keepAliveTimeout = 60_000;
  return server;
}

/** Splits a request target without throwing on odd ones, such as "//". */
function target(req) {
  const [path, query = ''] = req.url.split('?', 2);
  return { path, query };
}

/** @param {http.Server} server @param {number} port 0 picks a free one @returns {Promise<{port: number, close: () => Promise<void>}>} */
export async function listen(server, port = 0) {
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, '127.0.0.1', resolve);
  });
  const close = () => new Promise((resolve) => {
    server.close(() => resolve());
    server.closeAllConnections(); // also those in the middle of an answer
  });
  return { port: server.address().port, close };
}

/**
 * The public door: the gateway, plus `/health` and `/metrics`.
 * @param {import('./gateway.js').Gateway} gateway @param {{health: () => object}} o
 */
export function customerDoor(gateway, { health }) {
  return door(async (req, res) => {
    const { path, query } = target(req);
    if (path === '/health') return send(res, { status: 200, body: health() });
    if (path === '/metrics') return send(res, { status: 200, body: gateway.metrics.render(), type: 'text/plain; version=0.0.4; charset=utf-8' });
    const answer = await gateway.handle({ method: req.method, path, query, headers: req.headers, body: req });
    // Whoever was refused before the body was read may still be sending it. Do not wait for the rest.
    if (!req.complete) answer.headers.connection = 'close';
    return send(res, answer);
  });
}

/** The internal door of one application server. @param {import('./server.js').AppServer} app */
export function serverDoor(app) {
  return door(async (req, res) => {
    try {
      const message = JSON.parse(await readBody(req, INTERNAL_BYTES));
      const answer = await (req.url === '/control' ? Promise.resolve().then(() => app.control(message)) : app.handle(message)).catch(answerOf);
      send(res, { status: 200, body: answer });
    } catch {
      // A bug or a dying server. The other side must not take this for an answer, so there is none.
      res.destroy();
    }
  });
}

/** The admin door. @param {{handle: Function}} admin */
export function adminDoor(admin) {
  return door(async (req, res) => {
    const { path, query } = target(req);
    const text = await readBody(req, 16_384).catch(() => null);
    const answer = text === null ? { status: 413, body: { error: 'too_large' } } : await admin.handle({ method: req.method, path, query, headers: req.headers, body: text });
    send(res, answer);
  });
}

