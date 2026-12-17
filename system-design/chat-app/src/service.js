/**
 * The HTTP API, on node:http with no framework. Clients send with ordinary
 * requests and receive in real time over one Server-Sent Events stream.
 *
 * Identity: every request carries `X-User-Id` (and `X-Device-Id`, default
 * "default"). That stands in for authentication; a real service derives the
 * user from a verified token and never trusts a header the client sets.
 *
 *   GET    /health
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
 *   GET    /presence/:user
 *   GET    /events                                text/event-stream; honours Last-Event-ID
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { ChatError } from './errors.js';
import { USER_ID_PATTERN } from './conversations.js';
import { formatSse } from './sse.js';

/** Largest accepted request body. */
export const MAX_BODY_BYTES = 16 * 1024;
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
 * @param {http.ServerResponse} res
 * @returns {import('./hub.js').Sink}
 */
function sseSink(res) {
  return {
    send(event) {
      if (res.writableEnded || res.destroyed) throw new Error('stream closed');
      res.write(formatSse(event));
    },
    close() {
      if (!res.writableEnded) res.end();
    },
  };
}

/**
 * Builds the request handler.
 * @param {import('./chat.js').ChatService} app
 * @param {{keepAliveMs?: number}} [options] SSE comment ping interval; 0 disables it (tests)
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(app, { keepAliveMs = 15_000 } = {}) {
  return async (req, res) => {
    try {
      const url = new URL(req.url, 'http://placeholder');
      const parts = url.pathname.split('/').filter(Boolean).map(decodeURIComponent);
      const method = req.method;
      if (url.pathname === '/health' && method === 'GET') return sendJson(res, 200, { status: 'ok', connections: app.hub.size });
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
        const timer = keepAliveMs > 0 ? setInterval(() => res.write(': ping\n\n'), keepAliveMs) : null;
        timer?.unref();
        res.on('close', () => {
          if (timer) clearInterval(timer);
          app.disconnect(user, device, sink);
        });
        app.connect(user, device, sink, { lastEventId });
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
        return sendJson(res, 200, app.presenceOf(parts[1]));
      }
      throw new ChatError(404, 'not found');
    } catch (err) {
      if (res.headersSent) return res.end();
      if (err instanceof ChatError) return sendJson(res, err.status, { error: err.message });
      if (err instanceof URIError) return sendJson(res, 400, { error: 'malformed path' });
      // Unknown errors: log for operators, but never leak internals to clients.
      console.error(err);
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
export function createServer(app, options) {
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
