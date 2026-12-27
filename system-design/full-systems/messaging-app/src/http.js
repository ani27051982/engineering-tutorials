/**
 * The HTTP API on node:http, no framework. Every /v1 route but registration
 * needs `Authorization: Bearer <device token>`.
 *
 *   POST /v1/devices                   register a device {deviceList, deviceId, signedPreKey, oneTimePreKeys, proof}
 *                                      (a new account key for an existing user: with one of their device tokens)
 *   PUT  /v1/devices/list              primary posts a new signed device list (unlink)
 *   GET  /v1/users/{userId}/devices    the signed device list
 *   GET  /v1/keys/{userId}?devices=    pre-key bundles (pops one one-time pre-key per device)
 *   POST /v1/keys/prekeys              top up one-time pre-keys
 *   POST /v1/messages                  {conversationId, clientMsgId, shared?, devices: [{deviceId, body?}], ttlSec?}
 *                                      200 {seq, prev, serverTs, deduped}; 409 {missing, extra, members?}
 *   POST /v1/messages/direct           {toDevice, body} to one of your own devices (history sync)
 *   GET  /v1/inbox?max=&wait=          long poll: entries oldest first, or wait up to `wait` ms
 *   POST /v1/inbox/ack                 {ids} deletes them (and makes "delivered" receipts)
 *   POST /v1/receipts                  {conversationId, seqs} read receipts
 *   POST /v1/media                     application/octet-stream ciphertext -> {blobId, size, sha256}
 *   GET  /v1/media/{blobId}            the ciphertext
 *   POST /v1/groups                    {groupId, members}
 *   POST /v1/groups/{groupId}/members  {add, remove}
 *   PUT  /v1/settings                  {lastSeen: everyone|contacts|nobody, readReceipts: bool}
 *   PUT  /v1/contacts                  {contacts: [userId]}
 *   GET  /v1/presence/{userId}         what you may see of their online / last seen
 *   GET  /health, GET /metrics
 *   POST /admin/gateways/{id}/crash|restart   (X-Admin-Token) plays a gateway crash
 *
 * Long polling stands in for the socket a mobile client would keep open:
 * the first poll of a device opens a "connection" on a gateway (through the
 * connection registry), and it stays registered while the device keeps
 * polling (idle timeout 60 s). A message for the device wakes its parked
 * poll at once. A gateway crash ends every parked poll with 503; the
 * client polls again and lands on another gateway with a new epoch. One poll
 * per device waits at a time: a newer one (the phone changed networks, the
 * old request hangs somewhere) ends the older one with an empty answer.
 *
 * Logging: one line per request with its request id, route, status and
 * duration, and a few ids and counts. Never a body: see log.js.
 * @module http
 *
 * Author: Animesh Kumar Dubey
 */

import { fail, USER_ID } from './directory.js';
import { idFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { GROUP_ID } from './service.js';

/** Printed in the guide, so everybody knows it: fine for playing a crash on this machine, never proof of who someone is. */
export const PUBLIC_ADMIN_TOKEN = 'dev-admin-token';
const BLOB_ID = /^m-[0-9a-f]{24}$/;
const MAX_JSON = 2 * 1024 * 1024;
const MAX_WAIT_MS = 30_000;

/** Fixed route labels for metrics (never an id). */
export function routeOf(method, path) {
  if (path === '/v1/devices') return 'devices_register';
  if (path === '/v1/devices/list') return 'devices_list_update';
  if (/^\/v1\/users\/[^/]+\/devices$/.test(path)) return 'devices_get';
  if (path === '/v1/keys/prekeys') return 'prekeys_upload';
  if (path.startsWith('/v1/keys/')) return 'keys_get';
  if (path === '/v1/messages') return 'messages_send';
  if (path === '/v1/messages/direct') return 'messages_direct';
  if (path === '/v1/inbox') return 'inbox_poll';
  if (path === '/v1/inbox/ack') return 'inbox_ack';
  if (path === '/v1/receipts') return 'receipts';
  if (path === '/v1/media') return 'media_upload';
  if (path.startsWith('/v1/media/')) return 'media_get';
  if (path === '/v1/groups') return 'groups_create';
  if (/^\/v1\/groups\/[^/]+\/members$/.test(path)) return 'groups_members';
  if (path === '/v1/settings') return 'settings';
  if (path === '/v1/contacts') return 'contacts';
  if (path.startsWith('/v1/presence/')) return 'presence';
  if (path === '/health') return 'health';
  if (path === '/metrics') return 'metrics';
  if (path.startsWith('/admin/')) return 'admin';
  return 'other';
}

const METHODS = {
  devices_register: 'POST', devices_list_update: 'PUT', devices_get: 'GET', prekeys_upload: 'POST', keys_get: 'GET',
  messages_send: 'POST', messages_direct: 'POST', inbox_poll: 'GET', inbox_ack: 'POST', receipts: 'POST',
  media_upload: 'POST', media_get: 'GET', groups_create: 'POST', groups_members: 'POST', settings: 'PUT', contacts: 'PUT',
  presence: 'GET', health: 'GET', metrics: 'GET', admin: 'POST',
};

async function readBody(req, limit) {
  const chunks = [];
  let size = 0;
  for await (const c of req) {
    size += c.length;
    if (size <= limit) chunks.push(c);
    // Read on without keeping it, so the client gets to see the answer, but not without end.
    else if (size > 4 * limit) break;
  }
  if (size > limit) throw fail(413, 'body too large');
  return Buffer.concat(chunks);
}

async function readJson(req) {
  const raw = (await readBody(req, MAX_JSON)).toString('utf8');
  if (!raw) return {};
  try {
    const v = JSON.parse(raw);
    if (v === null || typeof v !== 'object' || Array.isArray(v)) throw new Error();
    return v;
  } catch {
    throw fail(400, 'body must be a JSON object');
  }
}

function json(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'content-length': Buffer.byteLength(body), 'cache-control': 'no-store' });
  res.end(body);
  return status;
}

/**
 * Long-poll sessions: one per device, registered on a gateway.
 */
class PollSessions {
  constructor(server, clock, idleMs = 60_000) {
    Object.assign(this, { server, clock, idleMs });
    this.byDevice = new Map();
  }

  /** The device's session, opening a connection if it has none. */
  open(deviceId) {
    let s = this.byDevice.get(deviceId);
    if (s) return s;
    s = { deviceId, waiter: null, pending: false, idle: null, closed: false };
    const r = this.server.connect(deviceId, {
      notify: () => {
        if (s.waiter) s.waiter('data');
        else s.pending = true;
      },
      onClose: () => this.#close(s, 'gateway-crash'),
    });
    if (!r.ok) throw fail(503, `no gateway accepted the connection (${r.reason}); retry with backoff`);
    Object.assign(s, { gatewayId: r.gatewayId, epoch: r.epoch });
    this.byDevice.set(deviceId, s);
    return s;
  }

  #close(s, why) {
    if (s.closed) return;
    s.closed = true;
    this.clock.cancel(s.idle);
    if (this.byDevice.get(s.deviceId) === s) this.byDevice.delete(s.deviceId);
    if (why !== 'gateway-crash') this.server.disconnect(s.deviceId, s.gatewayId, s.epoch);
    s.waiter?.('closed');
  }

  /** Waits up to `ms` for a notify; resolves 'data', 'timeout', 'replaced', 'aborted' or 'closed'. */
  wait(s, ms, req) {
    if (s.pending) {
      s.pending = false;
      return Promise.resolve('data');
    }
    s.waiter?.('replaced');
    this.clock.cancel(s.idle);
    return new Promise((resolve) => {
      const done = (why) => {
        if (s.waiter !== done) return; // this poll has been answered; the waiter there now is a newer one
        s.waiter = null;
        this.clock.cancel(timer);
        req.off('close', onAbort);
        s.pending = false;
        this.#idle(s);
        resolve(why);
      };
      const onAbort = () => done('aborted');
      const timer = this.clock.after(ms, () => done('timeout'));
      s.waiter = done;
      req.on('close', onAbort);
    });
  }

  #idle(s) {
    this.clock.cancel(s.idle);
    if (!s.closed) s.idle = this.clock.after(this.idleMs, () => this.#close(s, 'idle'));
  }

  touch(s) {
    this.#idle(s);
  }

  closeAll() {
    for (const s of [...this.byDevice.values()]) this.#close(s, 'shutdown');
  }
}

/**
 * @param {object} o
 * @param {import('./service.js').MessengerServer} o.server
 * @param {import('./metrics.js').Registry} o.registry
 * @param {ReturnType<import('./observability.js').createMetrics>} o.metrics
 * @param {object} [o.logger]
 * @param {string} [o.adminToken]
 * @returns {{handler: Function, sessions: PollSessions}}
 */
export function createHandler({ server, registry, metrics, logger = silentLogger, adminToken = PUBLIC_ADMIN_TOKEN }) {
  const sessions = new PollSessions(server, server.clock);
  const auth = (req) => {
    const h = req.headers.authorization;
    const token = typeof h === 'string' && h.startsWith('Bearer ') ? h.slice(7) : null;
    return server.directory.authenticate(token);
  };

  const isAdmin = (req) => adminToken !== '' && req.headers['x-admin-token'] === adminToken;
  /**
   * Stands in for the phone number check of a real service: the caller holds a token of one of this
   * user's devices, or an admin token that the operator chose.
   */
  const ownerVerified = (req, userId) => {
    if (isAdmin(req) && adminToken !== PUBLIC_ADMIN_TOKEN) return true;
    try {
      return auth(req).userId === userId;
    } catch {
      return false;
    }
  };

  const routes = {
    async devices_register(req, res, _url, ctx) {
      const body = await readJson(req);
      const r = server.directory.register(body, { ownerVerified: ownerVerified(req, body.deviceList?.userId) });
      ctx.fields = { userId: body.deviceList.userId, deviceId: r.deviceId, count: r.retired.length };
      return json(res, 201, r);
    },
    async devices_list_update(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      const r = server.directory.updateList(d.deviceId, body.deviceList);
      ctx.fields = { deviceId: d.deviceId, removed: r.retired.length };
      return json(res, 200, r);
    },
    async devices_get(req, res, url) {
      auth(req);
      const userId = url.pathname.split('/')[3];
      if (!USER_ID.test(userId)) throw fail(400, 'user id like alice');
      return json(res, 200, { deviceList: server.directory.deviceList(userId) });
    },
    async keys_get(req, res, url, ctx) {
      const d = auth(req);
      const userId = url.pathname.slice('/v1/keys/'.length);
      if (!USER_ID.test(userId)) throw fail(400, 'user id like alice');
      const only = url.searchParams.get('devices');
      const r = server.directory.bundles(userId, only ? only.split(',').slice(0, 16) : null);
      ctx.fields = { deviceId: d.deviceId, count: r.bundles.length };
      return json(res, 200, r);
    },
    async prekeys_upload(req, res, _url, ctx) {
      const d = auth(req);
      const r = server.directory.uploadPreKeys(d.deviceId, await readJson(req));
      ctx.fields = { deviceId: d.deviceId, count: r.stored };
      return json(res, 200, r);
    },
    async messages_send(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      ctx.fields = { deviceId: d.deviceId, conversationId: typeof body.conversationId === 'string' ? body.conversationId.slice(0, 80) : null, clientMsgId: typeof body.clientMsgId === 'string' ? body.clientMsgId.slice(0, 64) : null };
      const r = server.send(d.deviceId, body);
      Object.assign(ctx.fields, { seq: r.seq, deduped: r.deduped, recipients: r.recipients });
      return json(res, 200, r);
    },
    async messages_direct(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      ctx.fields = { deviceId: d.deviceId };
      return json(res, 200, server.sendDirect(d.deviceId, body));
    },
    async inbox_poll(req, res, url, ctx) {
      const d = auth(req);
      const max = Math.min(1000, Math.max(1, Number(url.searchParams.get('max') ?? 100) || 100));
      const wait = Math.min(MAX_WAIT_MS, Math.max(0, Number(url.searchParams.get('wait') ?? 0) || 0));
      const s = sessions.open(d.deviceId);
      ctx.longPoll = true;
      let entries = server.fetch(d.deviceId, max);
      if (entries.length === 0 && wait > 0) {
        const why = await sessions.wait(s, wait, req);
        if (why === 'closed') throw fail(503, 'connection closed (gateway restart); poll again');
        if (why === 'aborted') return 499;
        entries = server.fetch(d.deviceId, max);
      } else sessions.touch(s);
      ctx.fields = { deviceId: d.deviceId, count: entries.length, gateway: s.gatewayId };
      return json(res, 200, { entries, gateway: s.gatewayId, preKeys: server.directory.preKeyCount(d.deviceId) });
    },
    async inbox_ack(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      const r = server.ack(d.deviceId, body.ids);
      ctx.fields = { deviceId: d.deviceId, count: r.acked };
      return json(res, 200, r);
    },
    async receipts(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      ctx.fields = { deviceId: d.deviceId, count: Array.isArray(body.seqs) ? body.seqs.length : 0 };
      return json(res, 200, server.markRead(d.deviceId, body));
    },
    async media_upload(req, res, _url, ctx) {
      const d = auth(req);
      const bytes = await readBody(req, 16 * 1024 * 1024);
      const r = server.media.put(bytes);
      ctx.fields = { deviceId: d.deviceId, blobId: r.blobId, bytes: r.size };
      return json(res, 201, r);
    },
    async media_get(req, res, url, ctx) {
      const d = auth(req);
      const id = url.pathname.slice('/v1/media/'.length);
      if (!BLOB_ID.test(id)) throw fail(400, 'blob id like m-<24 hex>');
      const b = server.media.get(id);
      if (!b) throw fail(404, 'no such blob (expired?)');
      ctx.fields = { deviceId: d.deviceId, blobId: id, bytes: b.length };
      res.writeHead(200, { 'content-type': 'application/octet-stream', 'content-length': b.length, 'cache-control': 'no-store' });
      res.end(b);
      return 200;
    },
    async groups_create(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      const r = server.createGroup(d.deviceId, body);
      ctx.fields = { deviceId: d.deviceId, groupId: body.groupId, members: body.members?.length ?? 0 };
      return json(res, 201, r);
    },
    async groups_members(req, res, url, ctx) {
      const d = auth(req);
      const groupId = url.pathname.split('/')[3];
      if (!GROUP_ID.test(groupId)) throw fail(400, 'group id');
      const body = await readJson(req);
      const r = server.changeMembers(d.deviceId, groupId, { add: body.add ?? [], remove: body.remove ?? [] });
      ctx.fields = { deviceId: d.deviceId, groupId, seq: r.seq };
      return json(res, 200, r);
    },
    async settings(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      if (body.lastSeen !== undefined) server.presence.setVisibility(d.userId, body.lastSeen);
      if (body.readReceipts !== undefined) {
        if (typeof body.readReceipts !== 'boolean') throw fail(400, 'readReceipts: boolean');
        server.directory.user(d.userId).readReceipts = body.readReceipts;
      }
      ctx.fields = { deviceId: d.deviceId };
      return json(res, 200, { lastSeen: server.presence.visibility(d.userId), readReceipts: server.directory.user(d.userId).readReceipts });
    },
    async contacts(req, res, _url, ctx) {
      const d = auth(req);
      const body = await readJson(req);
      if (!Array.isArray(body.contacts) || body.contacts.length > 10_000) throw fail(400, 'contacts: up to 10,000 user ids');
      server.directory.setContacts(d.userId, body.contacts);
      ctx.fields = { deviceId: d.deviceId, count: body.contacts.length };
      return json(res, 200, { contacts: body.contacts.length });
    },
    async presence(req, res, url) {
      const d = auth(req);
      const target = url.pathname.slice('/v1/presence/'.length);
      if (!USER_ID.test(target)) throw fail(400, 'user id like alice');
      server.directory.user(target);
      return json(res, 200, server.presence.view(d.userId, target));
    },
    async health(_req, res) {
      return json(res, 200, {
        status: 'ok', gateways: Object.fromEntries([...server.gateways.gateways.values()].map((g) => [g.id, g.alive ? g.connections.size : 'down'])),
        inboxShards: server.inbox.ring.shards.length, inboxEntries: server.inbox.stats.depth, devices: server.directory.stats.registered - server.directory.stats.retired,
      });
    },
    async metrics(_req, res) {
      const text = registry.render();
      res.writeHead(200, { 'content-type': PROMETHEUS_CONTENT_TYPE, 'content-length': Buffer.byteLength(text) });
      res.end(text);
      return 200;
    },
    async admin(req, res, url, ctx) {
      if (!isAdmin(req)) throw fail(401, 'X-Admin-Token required');
      const m = /^\/admin\/gateways\/(gw-[0-9]{1,3})\/(crash|restart)$/.exec(url.pathname);
      if (!m || !server.gateways.gateways.has(m[1])) throw fail(404, 'unknown admin endpoint or gateway');
      if (m[2] === 'crash') {
        const dropped = server.gateways.crash(m[1]);
        ctx.fields = { gateway: m[1], count: dropped.length };
        logger.warn('gateway crashed (admin)', { gateway: m[1], count: dropped.length });
        return json(res, 200, { gateway: m[1], dropped: dropped.length });
      }
      server.gateways.restart(m[1]);
      return json(res, 200, { gateway: m[1], alive: true });
    },
  };

  const handler = async (req, res) => {
    const started = performance.now();
    let route = 'other';
    const requestId = idFrom(req.headers['x-request-id']);
    res.setHeader('x-request-id', requestId);
    const ctx = { fields: {}, longPoll: false };
    let status = 500;
    try {
      let url;
      try {
        url = new URL(req.url, 'http://local');
      } catch {
        throw fail(400, 'malformed request target'); // like `GET //`
      }
      route = routeOf(req.method, url.pathname);
      const fn = routes[route];
      if (!fn) status = json(res, 404, { error: 'not found' });
      else if (req.method !== METHODS[route]) status = json(res, 405, { error: 'method not allowed' });
      else status = await fn(req, res, url, ctx);
    } catch (err) {
      status = err.status ?? 500;
      const body = { error: status === 500 ? 'internal error' : err.message };
      if (err.missing) Object.assign(body, { missing: err.missing, extra: err.extra, members: err.members });
      if (status === 413) res.setHeader('connection', 'close'); // the rest of the body may still be on its way
      if (!res.headersSent) json(res, status, body);
      else res.destroy();
      if (status === 500) logger.error('request failed', { requestId, route, error: String(err.message).slice(0, 120) });
    } finally {
      const s = (performance.now() - started) / 1000;
      metrics.http.inc({ route, status: String(status) });
      if (!ctx.longPoll) metrics.httpLatency.observe({ route }, s);
      if (route !== 'metrics' && route !== 'health') logger.info('request', { requestId, method: req.method, route, status, ms: Math.round(s * 100_000) / 100, ...ctx.fields });
    }
  };
  return { handler, sessions };
}
