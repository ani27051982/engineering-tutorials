/**
 * The HTTP API, on node:http with no framework. Clients send with ordinary
 * requests and receive in real time over one Server-Sent Events stream.
 *
 * Identity: every request except /health and /metrics carries `X-User-Id`
 * (and `X-Device-Id`, default "default"). That stands in for authentication;
 * a real service derives the user from a verified token and never trusts a
 * header the client sets.
 *
 *   GET    /health
 *   GET    /metrics                               Prometheus text format (no identity needed)
 *   GET    /conversations                         the caller's conversations
 *   POST   /conversations                         {type:"direct", with} | {type:"group", name, members}
 *   GET    /conversations/:id
 *   POST   /conversations/:id/members             {user}
 *   DELETE /conversations/:id/members/:user
 *   POST   /conversations/:id/messages            {body, clientMsgId} -> 201 (200 for a retried clientMsgId)
 *   GET    /conversations/:id/messages?after=&limit=
 *   POST   /conversations/:id/read                {seq}
 *   GET    /conversations/:id/messages/:seq/receipts
 *   GET    /sync?limit=                           entries after this device's cursor
 *   POST   /sync/ack                              {cursor}
 *   POST   /presence/heartbeat
 *   GET    /presence/:user                        yourself or a contact, else 404
 *   GET    /events                                text/event-stream; honours Last-Event-ID
 *
 * Observability: every response carries `X-Request-Id` (the caller's when
 * it is well formed, so a trace started at the load balancer keeps its id),
 * every request writes one JSON log line with that id, and `GET /metrics`
 * exposes request counts and latency by route plus chat counters (messages
 * stored and deduplicated, events pushed by type, open streams, online
 * users, replayed entries). Route labels are a fixed set, never the raw
 * path, so a conversation id never becomes a time series.
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { ChatError } from './errors.js';
import { USER_ID_PATTERN } from './conversations.js';
import { requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE, Registry } from './metrics.js';
import { formatSse } from './sse.js';

/** Latency buckets for HTTP requests, in seconds (0.1 ms to 1 s). */
export const HTTP_BUCKETS = [0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1];

/**
 * The route label of a request: one of a fixed set of names.
 * @param {string} pathname
 * @returns {string}
 */
export function routeOf(pathname) {
  const parts = pathname.split('/').filter(Boolean);
  if (pathname === '/health') return 'health';
  if (pathname === '/metrics') return 'metrics';
  if (pathname === '/events') return 'events';
  if (pathname === '/sync') return 'sync';
  if (pathname === '/sync/ack') return 'sync_ack';
  if (pathname === '/presence/heartbeat') return 'heartbeat';
  if (parts[0] === 'presence' && parts.length === 2) return 'presence';
  if (parts[0] === 'conversations') {
    if (parts.length === 1) return 'conversations';
    if (parts.length === 2) return 'conversation';
    if (parts[2] === 'members') return 'members';
    if (parts[2] === 'read' && parts.length === 3) return 'read';
    if (parts[2] === 'messages' && parts.length === 3) return 'messages';
    if (parts[2] === 'messages' && parts.length === 5 && parts[4] === 'receipts') return 'receipts';
  }
  return 'other';
}

/**
 * Registers the service's metrics on a registry and returns them.
 * @param {Registry} registry
 * @param {import('./chat.js').ChatService} app
 * @returns {object}
 */
export function chatMetrics(registry, app) {
  const m = {
    requests: registry.counter('http_requests_total', 'HTTP requests by route and status.'),
    latency: registry.histogram('http_request_duration_seconds', 'Time to answer (for /events: to open the stream), by route.', { buckets: HTTP_BUCKETS }),
    messages: registry.counter('chat_messages_total', 'Messages sent, by result (stored, duplicate retry).'),
    pushed: registry.counter('chat_events_pushed_total', 'Live events pushed to device streams, by event type (replays and resync are counted separately).'),
    replayed: registry.counter('chat_replayed_entries_total', 'Inbox entries replayed to reconnecting streams.'),
    resyncs: registry.counter('chat_resync_total', 'Reconnects whose backlog was too big to replay.'),
    streams: registry.gauge('chat_open_streams', 'Open event streams (devices connected).'),
    online: registry.gauge('chat_online_users', 'Users reported online.'),
  };
  registry.onCollect(() => {
    for (const [event, n] of app.hub.pushedByEvent) m.pushed.sync({ event }, n);
    m.streams.set({}, app.hub.size);
    m.online.set({}, app.presence.onlineCount);
  });
  return m;
}

/** Largest accepted request body. */
export const MAX_BODY_BYTES = 16 * 1024;
/** Unsent live bytes one stream may queue in memory before it is dropped as too slow. */
export const MAX_STREAM_BUFFER_BYTES = 1024 * 1024;
/** Reconnect delay suggested to EventSource clients, in ms. */
export const SSE_RETRY_MS = 3000;

/**
 * Reads a JSON object body with a size limit.
 * @param {http.IncomingMessage} req
 * @returns {Promise<object>}
 */
async function readJson(req) {
  const type = req.headers['content-type'] ?? '';
  if (!type.startsWith('application/json')) throw new ChatError(415, 'Content-Type must be application/json');
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) throw new ChatError(413, 'request body too large');
    chunks.push(chunk);
  }
  let body;
  try {
    body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new ChatError(400, 'body is not valid JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new ChatError(400, 'body must be a JSON object');
  return body;
}

function sendJson(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

/**
 * Parses an optional non-negative integer query parameter. Strict on
 * purpose: Number("") is 0 and parseInt("5abc") is 5, both of which would
 * quietly turn garbage into a valid cursor.
 * @param {URLSearchParams} params
 * @param {string} name
 * @param {number|undefined} fallback
 * @returns {number|undefined}
 */
export function intParam(params, name, fallback) {
  const raw = params.get(name);
  if (raw === null) return fallback;
  if (!/^\d{1,9}$/.test(raw)) throw new ChatError(400, `"${name}" must be a non-negative integer`);
  return Number(raw);
}

function identity(req) {
  const user = req.headers['x-user-id'];
  if (typeof user !== 'string' || !USER_ID_PATTERN.test(user)) throw new ChatError(401, 'missing or invalid X-User-Id');
  const device = req.headers['x-device-id'] ?? 'default';
  if (typeof device !== 'string' || !USER_ID_PATTERN.test(device)) throw new ChatError(400, 'invalid X-Device-Id');
  return { user, device };
}

/**
 * Turns an SSE response into a hub sink. Writing to a response that has
 * already ended throws, so the hub drops the sink instead of crashing.
 *
 * A device that stops reading (a phone in a tunnel) does not make write()
 * fail: Node queues the bytes in memory. So once the stream is live
 * (`goLive`), more than MAX_STREAM_BUFFER_BYTES of unsent events drops it;
 * the device reconnects and resumes from its inbox. The replay is not
 * counted, because REPLAY_LIMIT already bounds it.
 * @param {http.ServerResponse} res
 * @returns {import('./hub.js').Sink & {goLive: () => void, ping: () => void}}
 */
function sseSink(res) {
  let maxQueued = Infinity;
  return {
    send(event) {
      if (res.writableEnded || res.destroyed) throw new Error('stream closed');
      if (res.writableLength > maxQueued) {
        res.destroy();
        throw new Error('the device reads too slowly');
      }
      res.write(formatSse(event));
    },
    goLive() {
      maxQueued = res.writableLength + MAX_STREAM_BUFFER_BYTES;
    },
    ping() {
      // An ended stream still open one interval later cannot deliver its last bytes.
      if (res.writableEnded) res.destroy();
      else res.write(': ping\n\n');
    },
    close() {
      // end() waits until every queued byte is sent, which on a dead connection
      // is never; the bytes are in the inbox, so drop the connection instead.
      if (res.writableLength > 0) res.destroy();
      else if (!res.writableEnded) res.end();
    },
  };
}

/**
 * Builds the request handler.
 * @param {import('./chat.js').ChatService} app
 * @param {object} [options]
 * @param {number} [options.keepAliveMs] SSE comment ping interval; 0 disables it (tests)
 * @param {Registry} [options.metrics] where metrics are registered (a fresh registry by default)
 * @param {{info: Function, error: Function}} [options.logger] structured logger (silent by default)
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(app, { keepAliveMs = 15_000, metrics = new Registry(), logger = silentLogger } = {}) {
  const m = chatMetrics(metrics, app);
  const handle = createRoutes(app, { keepAliveMs, metrics, m, logger });
  return async (req, res) => {
    const started = performance.now();
    const requestId = requestIdFrom(req.headers['x-request-id']);
    res.setHeader('X-Request-Id', requestId);
    let route = 'other';
    try {
      route = routeOf(new URL(req.url, 'http://placeholder').pathname);
    } catch {
      // A malformed URL is answered with 400 by the routes below; keep the label.
    }
    await handle(req, res, logger.child({ requestId }));
    const status = String(res.statusCode);
    const seconds = (performance.now() - started) / 1000;
    m.requests.inc({ route, status });
    m.latency.observe({ route }, seconds);
    logger.info('request', { requestId, method: req.method, route, status: res.statusCode, ms: Math.round(seconds * 1e5) / 100 });
  };
}

/** @throws {ChatError} 400 for a target that is not a URL, such as "//" */
function parseUrl(target) {
  try {
    return new URL(target, 'http://placeholder');
  } catch {
    throw new ChatError(400, 'malformed path');
  }
}

function createRoutes(app, { keepAliveMs, metrics, m }) {
  return async (req, res, log) => {
    try {
      const url = parseUrl(req.url);
      const parts = url.pathname.split('/').filter(Boolean).map(decodeURIComponent);
      const method = req.method;
      if (url.pathname === '/health' && method === 'GET') return sendJson(res, 200, { status: 'ok', connections: app.hub.size });
      if (url.pathname === '/metrics') {
        if (method !== 'GET') throw new ChatError(405, 'use GET');
        const body = metrics.render();
        res.writeHead(200, { 'Content-Type': PROMETHEUS_CONTENT_TYPE, 'Content-Length': Buffer.byteLength(body) });
        return res.end(body);
      }
      const { user, device } = identity(req);

      if (url.pathname === '/events') {
        if (method !== 'GET') throw new ChatError(405, 'use GET');
        res.writeHead(200, {
          'Content-Type': 'text/event-stream; charset=utf-8',
          'Cache-Control': 'no-cache, no-transform',
          Connection: 'keep-alive',
          // Tells nginx-style proxies not to buffer the stream.
          'X-Accel-Buffering': 'no',
        });
        res.write(formatSse({ retry: SSE_RETRY_MS, comment: 'connected' }));
        const sink = sseSink(res);
        const header = req.headers['last-event-id'];
        const lastEventId = typeof header === 'string' && /^\d{1,9}$/.test(header) ? Number(header) : null;
        // A write that fails late reports it here; with no listener it would end the process.
        res.on('error', () => {});
        const timer = keepAliveMs > 0 ? setInterval(sink.ping, keepAliveMs) : null;
        timer?.unref();
        res.on('close', () => {
          if (timer) clearInterval(timer);
          app.disconnect(user, device, sink);
        });
        const { replayed, resync } = app.connect(user, device, sink, { lastEventId });
        sink.goLive();
        m.replayed.inc({}, replayed);
        if (resync) m.resyncs.inc();
        return undefined;
      }

      if (parts[0] === 'conversations') {
        if (parts.length === 1) {
          if (method === 'GET') return sendJson(res, 200, { conversations: app.conversationsOf(user) });
          if (method !== 'POST') throw new ChatError(405, 'use GET or POST');
          const body = await readJson(req);
          if (body.type === 'direct') return sendJson(res, 200, app.openDirect(user, body.with));
          if (body.type === 'group') return sendJson(res, 201, app.createGroup(user, body));
          throw new ChatError(400, '"type" must be "direct" or "group"');
        }
        const id = parts[1];
        if (parts.length === 2) {
          if (method !== 'GET') throw new ChatError(405, 'use GET');
          app.conversations.requireMember(id, user);
          return sendJson(res, 200, app.conversations.get(id));
        }
        if (parts[2] === 'members') {
          if (parts.length === 3 && method === 'POST') return sendJson(res, 200, app.addMember(user, id, (await readJson(req)).user));
          if (parts.length === 4 && method === 'DELETE') return sendJson(res, 200, app.removeMember(user, id, parts[3]));
          throw new ChatError(405, 'use POST /members or DELETE /members/:user');
        }
        if (parts[2] === 'messages' && parts.length === 3) {
          if (method === 'GET') {
            const page = { after: intParam(url.searchParams, 'after', 0), limit: intParam(url.searchParams, 'limit', 50) };
            return sendJson(res, 200, app.history(user, id, page));
          }
          if (method !== 'POST') throw new ChatError(405, 'use GET or POST');
          const { message, duplicate } = app.send(user, id, await readJson(req));
          m.messages.inc({ result: duplicate ? 'duplicate' : 'stored' });
          return sendJson(res, duplicate ? 200 : 201, { message, duplicate });
        }
        if (parts[2] === 'messages' && parts.length === 5 && parts[4] === 'receipts') {
          if (method !== 'GET') throw new ChatError(405, 'use GET');
          if (!/^\d{1,9}$/.test(parts[3])) throw new ChatError(404, 'message not found');
          return sendJson(res, 200, app.receiptStatus(user, id, Number(parts[3])));
        }
        if (parts[2] === 'read' && parts.length === 3) {
          if (method !== 'POST') throw new ChatError(405, 'use POST');
          return sendJson(res, 200, app.markRead(user, id, (await readJson(req)).seq));
        }
      }

      if (url.pathname === '/sync') {
        if (method !== 'GET') throw new ChatError(405, 'use GET');
        return sendJson(res, 200, app.sync(user, device, intParam(url.searchParams, 'limit', 100)));
      }
      if (url.pathname === '/sync/ack') {
        if (method !== 'POST') throw new ChatError(405, 'use POST');
        return sendJson(res, 200, app.ack(user, device, (await readJson(req)).cursor));
      }
      if (url.pathname === '/presence/heartbeat') {
        if (method !== 'POST') throw new ChatError(405, 'use POST');
        return sendJson(res, 200, app.heartbeat(user, device));
      }
      if (parts[0] === 'presence' && parts.length === 2) {
        if (method !== 'GET') throw new ChatError(405, 'use GET');
        return sendJson(res, 200, app.presenceSeenBy(user, parts[1]));
      }
      throw new ChatError(404, 'not found');
    } catch (err) {
      if (res.headersSent) return res.end();
      if (err instanceof ChatError) return sendJson(res, err.status, { error: err.message });
      if (err instanceof URIError) return sendJson(res, 400, { error: 'malformed path' });
      if (req.destroyed && err?.code === 'ECONNRESET') {
        // The client hung up while sending its body. Nobody reads the answer; the
        // status (499, as nginx logs it) keeps this out of the 5xx error rate.
        res.statusCode = 499;
        return res.end();
      }
      // Unknown errors: log for operators, but never leak internals to clients.
      log.error('unhandled error', { error: String(err?.stack ?? err) });
      return sendJson(res, 500, { error: 'internal error' });
    }
  };
}

/**
 * Creates (but does not start) an http.Server for the app.
 * @param {import('./chat.js').ChatService} app
 * @param {{keepAliveMs?: number}} [options]
 * @returns {http.Server}
 */
export function createServer(app, options = {}) {
  return http.createServer(createHandler(app, options));
}

/**
 * Stops a server that may hold open event streams: server.close() alone
 * waits for every SSE response to end, which is never.
 * @param {http.Server} server
 * @param {import('./chat.js').ChatService} app
 * @returns {Promise<void>}
 */
export function stopServer(server, app) {
  app.hub.closeAll();
  return new Promise((resolve) => {
    server.close(() => resolve());
    server.closeAllConnections();
  });
}
