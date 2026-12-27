/**
 * How a device reaches the server. Two implementations with the same
 * async methods:
 *
 * - LocalTransport calls a MessengerServer in the same process (scenarios,
 *   unit tests). It can lose a response AFTER the server acted (to show
 *   that a retry with the same client message id is deduplicated) or lose
 *   a request BEFORE (to show that an ack that never arrived means the
 *   inbox sends the entry again).
 * - HttpTransport speaks the HTTP API with fetch (integration tests, the
 *   real load run). Long polling: GET /v1/inbox?wait=ms parks the request
 *   at the gateway until something arrives or the wait ends.
 * @module transport
 *
 * Author: Animesh Kumar Dubey
 */

import { b64, unb64 } from './crypto.js';

/** A failure the client may retry with the same request. */
export class NetworkError extends Error {
  constructor(message) {
    super(message);
    this.network = true;
  }
}

const apiError = (status, body) => Object.assign(new Error(body?.error ?? `HTTP ${status}`), { status, missing: body?.missing, extra: body?.extra, members: body?.members });

export class LocalTransport {
  /** @param {import('./service.js').MessengerServer} server */
  constructor(server) {
    this.server = server;
    this.deviceId = null;
    this.faults = { loseSendResponses: 0, loseAckRequests: 0 };
    this.calls = 0;
  }

  useToken(_token, deviceId) {
    this.deviceId = deviceId;
  }

  #call(fn) {
    this.calls++;
    try {
      return fn();
    } catch (err) {
      if (err.status) throw apiError(err.status, { error: err.message, missing: err.missing, extra: err.extra, members: err.members });
      throw err;
    }
  }

  async register(payload) {
    // In here there is no stranger to keep out: whoever calls is the user, as after the phone number check.
    return this.#call(() => this.server.directory.register(payload, { ownerVerified: true }));
  }

  async updateList(list) {
    return this.#call(() => this.server.directory.updateList(this.deviceId, list));
  }

  async deviceList(userId) {
    return this.#call(() => this.server.directory.deviceList(userId));
  }

  async bundles(userId, deviceIds) {
    return this.#call(() => this.server.directory.bundles(userId, deviceIds ?? null));
  }

  async uploadPreKeys(keys) {
    return this.#call(() => this.server.directory.uploadPreKeys(this.deviceId, keys));
  }

  async send(env) {
    const r = this.#call(() => this.server.send(this.deviceId, env));
    if (this.faults.loseSendResponses > 0) {
      this.faults.loseSendResponses--;
      throw new NetworkError('response lost after the server stored the message');
    }
    return r;
  }

  async sendDirect(m) {
    return this.#call(() => this.server.sendDirect(this.deviceId, m));
  }

  async poll({ max = 500 } = {}) {
    this.preKeyStock = this.#call(() => this.server.directory.preKeyCount(this.deviceId));
    return this.#call(() => this.server.fetch(this.deviceId, max));
  }

  async ack(ids) {
    if (this.faults.loseAckRequests > 0) {
      this.faults.loseAckRequests--;
      return { acked: 0, lost: true };
    }
    return this.#call(() => this.server.ack(this.deviceId, ids));
  }

  async markRead(r) {
    return this.#call(() => this.server.markRead(this.deviceId, r));
  }

  async uploadMedia(bytes) {
    return this.#call(() => this.server.media.put(bytes));
  }

  async getMedia(blobId) {
    const b = this.#call(() => this.server.media.get(blobId));
    if (!b) throw apiError(404, { error: 'no such blob' });
    return b;
  }

  async createGroup(g) {
    return this.#call(() => this.server.createGroup(this.deviceId, g));
  }

  async changeMembers(groupId, change) {
    return this.#call(() => this.server.changeMembers(this.deviceId, groupId, change));
  }
}

export class HttpTransport {
  /** @param {string} baseUrl like http://127.0.0.1:18147 */
  constructor(baseUrl, { requestIdPrefix = 'dev' } = {}) {
    this.baseUrl = baseUrl;
    this.token = null;
    this.deviceId = null;
    this.prefix = requestIdPrefix;
    this.n = 0;
  }

  useToken(token, deviceId) {
    this.token = token;
    this.deviceId = deviceId;
  }

  async #req(method, path, body, { raw = false, signal } = {}) {
    const headers = { 'x-request-id': `${this.prefix}-${++this.n}` };
    if (this.token) headers.authorization = `Bearer ${this.token}`;
    let payload;
    if (raw) {
      headers['content-type'] = 'application/octet-stream';
      payload = body;
    } else if (body !== undefined) {
      headers['content-type'] = 'application/json';
      payload = JSON.stringify(body);
    }
    let res;
    try {
      res = await fetch(this.baseUrl + path, { method, headers, body: payload, signal });
    } catch (err) {
      throw new NetworkError(err.message);
    }
    if (res.status >= 500) {
      await res.arrayBuffer();
      throw new NetworkError(`HTTP ${res.status}`);
    }
    if ((res.headers.get('content-type') ?? '').startsWith('application/octet-stream')) {
      if (res.status !== 200) throw apiError(res.status, {});
      return Buffer.from(await res.arrayBuffer());
    }
    const text = await res.text();
    const json = text ? JSON.parse(text) : {};
    if (res.status >= 400) throw apiError(res.status, json);
    return json;
  }

  register(payload) {
    return this.#req('POST', '/v1/devices', payload);
  }

  updateList(list) {
    return this.#req('PUT', '/v1/devices/list', { deviceList: list });
  }

  deviceList(userId) {
    return this.#req('GET', `/v1/users/${userId}/devices`).then((r) => r.deviceList);
  }

  bundles(userId, deviceIds) {
    return this.#req('GET', `/v1/keys/${userId}${deviceIds ? `?devices=${deviceIds.join(',')}` : ''}`);
  }

  uploadPreKeys(keys) {
    return this.#req('POST', '/v1/keys/prekeys', keys);
  }

  send(env) {
    return this.#req('POST', '/v1/messages', env);
  }

  sendDirect(m) {
    return this.#req('POST', '/v1/messages/direct', m);
  }

  async poll({ max = 500, wait = 0 } = {}) {
    const r = await this.#req('GET', `/v1/inbox?max=${max}&wait=${wait}`);
    this.preKeyStock = r.preKeys;
    return r.entries;
  }

  ack(ids) {
    return this.#req('POST', '/v1/inbox/ack', { ids });
  }

  markRead(r) {
    return this.#req('POST', '/v1/receipts', r);
  }

  uploadMedia(bytes) {
    return this.#req('POST', '/v1/media', bytes, { raw: true });
  }

  getMedia(blobId) {
    return this.#req('GET', `/v1/media/${blobId}`);
  }

  createGroup(g) {
    return this.#req('POST', '/v1/groups', g);
  }

  changeMembers(groupId, change) {
    return this.#req('POST', `/v1/groups/${groupId}/members`, change);
  }

  presence(userId) {
    return this.#req('GET', `/v1/presence/${userId}`);
  }
}

export { b64, unb64 };
