/**
 * The messenger server: everything the server does, none of which needs a
 * plaintext.
 *
 *   directory      users, signed device lists, pre-key bundles, tokens
 *   conversations  1:1 ("dm:alice:bob") and groups ("g:<id>"), members,
 *                  next sequence number
 *   send           check membership, check the sender encrypted for EXACTLY
 *                  the current devices (409 with missing / extra otherwise),
 *                  dedupe by (sender device, client message id), assign the
 *                  conversation's next seq, write one inbox entry per
 *                  recipient device, then nudge each device's gateway or
 *                  wake it by push
 *   fetch / ack    the device reads its inbox oldest first and acks; acked
 *                  entries are deleted and turn into "delivered" receipts
 *   receipts       delivered (generated on ack) and read (sent by the
 *                  reader), routed to the sender's devices, unsequenced
 *   expire         TTL on inbox entries, media blobs, dedupe records
 *
 * Tables (see README): conversations(conversation_id PK, kind, next_seq),
 * group_members(group_id, user_id) PK + index by user_id,
 * inbox(user_id, device_id, entry_id) partitioned by user_id,
 * message_bodies(body_id PK, refs), send_dedupe(sender_device_id,
 * client_msg_id) PK with a 7 day TTL, device_cursor(device_id,
 * conversation_id) -> last seq written for that device (the `prev` chain).
 * @module service
 *
 * Author: Animesh Kumar Dubey
 */

import { b64, unb64 } from './crypto.js';
import { Directory, fail, USER_ID } from './directory.js';
import { GatewayCluster } from './gateway.js';
import { DEFAULT_TTL_MS, InboxStore } from './inbox.js';
import { silentLogger } from './log.js';
import { MediaStore } from './media.js';
import { PresenceService } from './presence.js';
import { PushService } from './push.js';

export const GROUP_ID = /^[a-z0-9_-]{1,32}$/;
export const CLIENT_MSG_ID = /^[A-Za-z0-9_.:-]{1,64}$/;
export const MAX_BODY_BYTES = 64 * 1024;
export const MAX_GROUP_SIZE = 1024;
const DEDUPE_TTL_MS = 7 * 24 * 3600 * 1000;

/** The id of the 1:1 conversation of two users (the same from both sides). */
export function dmId(a, b) {
  return a < b ? `dm:${a}:${b}` : `dm:${b}:${a}`;
}

export class MessengerServer {
  /**
   * @param {object} o
   * @param {{now(): number, after(ms: number, fn: Function): object, cancel(h: object): void}} o.clock
   * @param {(n: number) => Buffer} o.rand
   * @param {number} [o.inboxShards]
   * @param {number} [o.gateways]
   * @param {number} [o.acceptPerSec] handshakes per second per gateway
   * @param {number} [o.rejectCost] share of a handshake a refused attempt costs
   * @param {number} [o.leaseMs]
   * @param {number} [o.inboxTtlMs]
   * @param {object} [o.logger]
   * @param {(deviceId: string, payload: object) => void} [o.onWake]
   */
  constructor({ clock, rand, inboxShards = 4, gateways = 4, acceptPerSec = Infinity, rejectCost = 0.3, leaseMs = 10_000, inboxTtlMs = DEFAULT_TTL_MS, logger = silentLogger, onWake = null, gatewayPick = 'least-connections' }) {
    Object.assign(this, { clock, rand, logger });
    this.directory = new Directory({ rand, clock });
    this.inbox = new InboxStore({ shards: inboxShards, ttlMs: inboxTtlMs });
    this.gateways = new GatewayCluster({ count: gateways, clock, acceptPerSec, rejectCost, leaseMs, pick: gatewayPick });
    this.push = new PushService({ onWake, clock });
    this.media = new MediaStore({ rand, clock });
    this.presence = new PresenceService({ clock, isOnline: (u) => this.isOnline(u), isContact: (o, x) => this.directory.isContact(o, x) });
    this.conversations = new Map();
    this.dedupe = new Map();
    this.cursor = new Map(); // `${deviceId}|${conversationId}` -> last seq written for that device
    this.receiptState = new Map();
    this.stats = {
      accepted: 0, deduped: 0, rejected409: 0, entriesWritten: 0, pushedLive: 0, wakes: 0, receiptsRouted: 0,
      readReceipts: 0, expiredRelinked: 0, systemMessages: 0, uploadBytes: 0, sharedBodies: 0,
    };
    this.onAccepted = null; // (conversationId, seq, recipients) for metrics
    this.onAcked = null; // (entry, now) for the delivery latency histogram
    this.directory.onRetire = (d) => {
      this.inbox.dropDevice(d.userId, d.deviceId);
      const r = this.gateways.registry.lookup(d.deviceId);
      if (r) this.gateways.disconnect(d.deviceId, r.gatewayId, r.epoch);
      this.gateways.registry.forget(d.deviceId);
      this.push.connected(d.deviceId);
      for (const k of this.cursor.keys()) if (k.startsWith(`${d.deviceId}|`)) this.cursor.delete(k);
    };
  }

  // ---------------------------------------------------------------------------
  // conversations
  // ---------------------------------------------------------------------------

  /** @returns {object} the conversation (1:1 ones are made on first use) */
  conversation(conversationId) {
    let c = this.conversations.get(conversationId);
    if (c) return c;
    const m = typeof conversationId === 'string' ? /^dm:([a-z0-9_]{1,32}):([a-z0-9_]{1,32})$/.exec(conversationId) : null;
    if (!m || m[1] >= m[2]) throw fail(404, 'no such conversation (1:1 ids are dm:<a>:<b>, sorted)');
    this.directory.user(m[1]);
    this.directory.user(m[2]);
    c = { id: conversationId, kind: 'dm', members: new Set([m[1], m[2]]), admins: new Set(), seq: 0 };
    this.conversations.set(conversationId, c);
    return c;
  }

  #member(c, userId) {
    if (!c.members.has(userId)) throw fail(403, 'not a member of this conversation');
  }

  /** Every active device of every member, except `exceptDevice`. */
  recipientDevices(c, exceptDevice = null) {
    const out = [];
    for (const u of [...c.members].sort()) for (const d of this.directory.activeDevices(u)) if (d !== exceptDevice) out.push(d);
    return out;
  }

  /** Creates a group; the creator is its admin. */
  createGroup(byDeviceId, { groupId, members }) {
    const by = this.directory.device(byDeviceId);
    if (typeof groupId !== 'string' || !GROUP_ID.test(groupId)) throw fail(400, 'groupId: 1 to 32 of a-z 0-9 _ -');
    if (!Array.isArray(members) || members.some((u) => typeof u !== 'string' || !USER_ID.test(u))) throw fail(400, 'members: user ids');
    const id = `g:${groupId}`;
    if (this.conversations.has(id)) throw fail(409, 'group exists');
    const all = new Set([by.userId, ...members]);
    if (all.size > MAX_GROUP_SIZE) throw fail(400, `at most ${MAX_GROUP_SIZE} members`);
    for (const u of all) this.directory.user(u);
    const c = { id, kind: 'group', members: all, admins: new Set([by.userId]), seq: 0 };
    this.conversations.set(id, c);
    const sys = this.#system(c, by, { action: 'create', members: [...all].sort() });
    this.logger.info('group created', { groupId, members: all.size });
    return { conversationId: id, ...sys };
  }

  /** Adds and removes members (admins only); one sequenced system message. */
  changeMembers(byDeviceId, groupId, { add = [], remove = [] }) {
    const by = this.directory.device(byDeviceId);
    const c = this.conversation(`g:${groupId}`);
    if (!c.admins.has(by.userId)) throw fail(403, 'only an admin changes members');
    if (!Array.isArray(add) || !Array.isArray(remove)) throw fail(400, 'add, remove: lists of user ids');
    for (const u of [...add, ...remove]) if (typeof u !== 'string' || !USER_ID.test(u)) throw fail(400, 'user ids only');
    for (const u of add) this.directory.user(u);
    const notify = new Set([...c.members, ...add]); // removed members get the notice, then nothing more
    const members = new Set([...notify].filter((u) => !remove.includes(u)));
    if (members.size > MAX_GROUP_SIZE) throw fail(400, `at most ${MAX_GROUP_SIZE} members`);
    c.members = members;
    for (const u of remove) c.admins.delete(u);
    // The whole list goes along: a member who was just added knows nobody else in the group yet.
    const sys = this.#system(c, by, { action: 'members', add: [...add].sort(), remove: [...remove].sort(), members: [...members].sort() }, notify);
    this.logger.info('group members changed', { groupId, added: add.length, removed: remove.length });
    return { conversationId: c.id, ...sys };
  }

  /** A sequenced, server-written message (membership changes). */
  #system(c, by, meta, users = c.members) {
    const seq = ++c.seq;
    const serverTs = this.clock.now();
    for (const u of [...users].sort()) {
      for (const d of this.directory.activeDevices(u)) {
        if (d === by.deviceId) continue;
        this.#write({ userId: u, deviceId: d, type: 'system', conversationId: c.id, seq, from: by.userId, fromDevice: by.deviceId, meta, serverTs });
      }
    }
    const prev = this.#advance(by.deviceId, c.id, seq);
    this.stats.systemMessages++;
    return { seq, prev, serverTs };
  }

  #advance(deviceId, conversationId, seq) {
    const key = `${deviceId}|${conversationId}`;
    const prev = this.cursor.get(key) ?? 0;
    this.cursor.set(key, seq);
    return prev;
  }

  #write(e) {
    const prev = this.#advance(e.deviceId, e.conversationId, e.seq);
    const entry = this.inbox.append({ ...e, prev });
    this.stats.entriesWritten++;
    entry.online = this.#notify(e.deviceId); // for the delivery latency metric
    return entry;
  }

  /** Unsequenced entries (receipts, history transfer). */
  #direct(e) {
    const entry = this.inbox.append({ seq: null, prev: null, conversationId: null, ...e, serverTs: this.clock.now() });
    this.stats.entriesWritten++;
    this.#notify(e.deviceId);
    return entry;
  }

  /** Tells the device that something waits; returns whether it was connected. */
  #notify(deviceId) {
    const conn = this.gateways.route(deviceId);
    if (conn) {
      this.stats.pushedLive++;
      conn.notify?.();
    } else if (this.push.wake(deviceId)) {
      this.stats.wakes++;
    }
    return conn !== null;
  }

  // ---------------------------------------------------------------------------
  // send
  // ---------------------------------------------------------------------------

  /**
   * Accepts one message.
   * @param {string} byDeviceId
   * @param {object} env {conversationId, clientMsgId, shared?: base64, devices: [{deviceId, body?: base64}], ttlSec?}
   * @returns {{seq: number, prev: number, serverTs: number, deduped: boolean, recipients: number}}
   */
  send(byDeviceId, env) {
    const by = this.directory.device(byDeviceId);
    if (!env || typeof env !== 'object') throw fail(400, 'body must be an object');
    if (typeof env.clientMsgId !== 'string' || !CLIENT_MSG_ID.test(env.clientMsgId)) throw fail(400, 'clientMsgId: 1 to 64 of A-Z a-z 0-9 _ . : -');
    const key = `${byDeviceId}|${env.clientMsgId}`;
    const seen = this.dedupe.get(key);
    if (seen) {
      // A retry after a lost acknowledgement: same answer, nothing written twice.
      this.stats.deduped++;
      return { ...seen.result, deduped: true };
    }
    const c = this.conversation(env.conversationId);
    this.#member(c, by.userId);
    if (!Array.isArray(env.devices)) throw fail(400, 'devices: [{deviceId, body?}]');
    const shared = env.shared === undefined || env.shared === null ? null : unb64(env.shared);
    if (shared && shared.length > MAX_BODY_BYTES) throw fail(413, 'shared body too large');
    if (!shared && env.devices.some((d) => !d?.body)) throw fail(400, 'every device needs a body when there is no shared body');
    const expected = this.recipientDevices(c, byDeviceId);
    const given = new Map();
    for (const d of env.devices) {
      if (!d || typeof d.deviceId !== 'string' || given.has(d.deviceId)) throw fail(400, 'devices: unique deviceIds');
      const body = d.body ? unb64(d.body) : null;
      if (body && body.length > MAX_BODY_BYTES) throw fail(413, 'device body too large');
      given.set(d.deviceId, body);
    }
    const missing = expected.filter((d) => !given.has(d));
    const extra = [...given.keys()].filter((d) => !expected.includes(d));
    if (missing.length || extra.length) {
      // The sender's view of someone's devices is stale (a new phone, an unlinked laptop, a reinstall).
      this.stats.rejected409++;
      // For a group, or of its member list: the sender may not have fetched the notice about a change yet.
      throw fail(409, 'device list changed', { missing, extra, ...(c.kind === 'group' ? { members: [...c.members].sort() } : {}) });
    }
    const ttlSec = env.ttlSec ?? 0;
    if (!Number.isInteger(ttlSec) || ttlSec < 0 || ttlSec > 90 * 86_400) throw fail(400, 'ttlSec: 0 to 90 days in seconds');
    const seq = ++c.seq;
    const serverTs = this.clock.now();
    const sharedBody = shared && expected.length > 0 ? this.inbox.putBody(shared) : null;
    if (sharedBody) this.stats.sharedBodies++;
    for (const d of expected) {
      const owner = this.directory.devices.get(d).userId;
      this.#write({
        userId: owner, deviceId: d, type: 'message', conversationId: c.id, seq, from: by.userId, fromDevice: byDeviceId,
        sharedBody, own: given.get(d), serverTs, ttlMs: ttlSec ? Math.min(ttlSec * 1000, this.inbox.ttlMs) : undefined,
      });
    }
    this.stats.uploadBytes += (shared?.length ?? 0) + [...given.values()].reduce((t, b) => t + (b?.length ?? 0), 0);
    const prev = this.#advance(byDeviceId, c.id, seq);
    const recipientsUsers = [...c.members].filter((u) => u !== by.userId);
    this.receiptState.set(`${c.id}|${seq}`, { from: by.userId, at: serverTs, users: recipientsUsers.length, delivered: new Set(), read: new Set() });
    const result = { seq, prev, serverTs, deduped: false, recipients: expected.length };
    this.dedupe.set(key, { at: serverTs, result });
    this.stats.accepted++;
    this.onAccepted?.(c.id, seq, expected.length);
    return result;
  }

  // ---------------------------------------------------------------------------
  // fetch, ack, receipts
  // ---------------------------------------------------------------------------

  /** The device's oldest entries, in API form (bodies base64). */
  fetch(deviceId, max = 100) {
    const d = this.directory.device(deviceId);
    return this.inbox.fetch(d.userId, deviceId, max).map((e) => ({
      id: e.id, type: e.type, conversationId: e.conversationId, seq: e.seq, prev: e.prev, from: e.from, fromDevice: e.fromDevice,
      shared: e.shared ? b64(e.shared) : null, own: e.own ? b64(e.own) : null, meta: e.meta ?? null, serverTs: e.serverTs,
      expiredBefore: e.expiredBefore ?? 0,
    }));
  }

  /**
   * Deletes acknowledged entries. The first ack of a message by any device
   * of a recipient user becomes a "delivered" receipt to the sender.
   * @returns {{acked: number}}
   */
  ack(deviceId, ids) {
    const d = this.directory.device(deviceId);
    if (!Array.isArray(ids) || ids.length > 1000) throw fail(400, 'ids: up to 1000 entry ids');
    const gone = this.inbox.ack(d.userId, deviceId, ids.filter((x) => typeof x === 'string'));
    const now = this.clock.now();
    const byTarget = new Map();
    for (const e of gone) {
      this.onAcked?.(e, now);
      if (e.type !== 'message' || e.keyOnly || e.from === d.userId) continue;
      const st = this.receiptState.get(`${e.conversationId}|${e.seq}`);
      if (!st || st.delivered.has(d.userId)) continue;
      st.delivered.add(d.userId);
      const k = `${e.from}|${e.conversationId}`;
      if (!byTarget.has(k)) byTarget.set(k, { from: e.from, conversationId: e.conversationId, seqs: [] });
      byTarget.get(k).seqs.push(e.seq);
    }
    for (const t of byTarget.values()) this.#receipt(t.from, d, t.conversationId, t.seqs, 'delivered');
    return { acked: gone.length };
  }

  /** Read receipts from the reader (skipped when the reader turned them off). */
  markRead(deviceId, { conversationId, seqs }) {
    const d = this.directory.device(deviceId);
    const c = this.conversation(conversationId);
    this.#member(c, d.userId);
    if (!Array.isArray(seqs) || seqs.length > 1000 || seqs.some((s) => !Number.isInteger(s))) throw fail(400, 'seqs: up to 1000 integers');
    if (!this.directory.user(d.userId).readReceipts) return { sent: 0 };
    const byFrom = new Map();
    for (const s of seqs) {
      const st = this.receiptState.get(`${conversationId}|${s}`);
      if (!st || st.from === d.userId || st.read.has(d.userId)) continue;
      st.read.add(d.userId);
      if (!byFrom.has(st.from)) byFrom.set(st.from, []);
      byFrom.get(st.from).push(s);
    }
    for (const [from, list] of byFrom) this.#receipt(from, d, conversationId, list, 'read');
    this.stats.readReceipts += byFrom.size;
    return { sent: byFrom.size };
  }

  #receipt(toUser, byDevice, conversationId, seqs, status) {
    for (const target of this.directory.activeDevices(toUser)) {
      this.#direct({ userId: toUser, deviceId: target, type: 'receipt', from: byDevice.userId, fromDevice: byDevice.deviceId, meta: { conversationId, seqs, status } });
      this.stats.receiptsRouted++;
    }
  }

  /**
   * An unsequenced, end-to-end encrypted message to one device of the
   * same user (history transfer to a newly linked device).
   */
  sendDirect(byDeviceId, { toDevice, body }) {
    const by = this.directory.device(byDeviceId);
    const to = this.directory.device(toDevice);
    if (to.userId !== by.userId) throw fail(403, 'direct messages go to your own devices only');
    const own = unb64(body);
    if (own.length === 0 || own.length > MAX_BODY_BYTES) throw fail(413, 'body: 1 byte to 64 KiB');
    this.#direct({ userId: to.userId, deviceId: toDevice, type: 'history', from: by.userId, fromDevice: byDeviceId, own });
    return { ok: true };
  }

  // ---------------------------------------------------------------------------
  // connections, presence, expiry
  // ---------------------------------------------------------------------------

  /** A device's connection reached a gateway. */
  connect(deviceId, conn = {}) {
    const d = this.directory.device(deviceId);
    const r = this.gateways.connect(deviceId, { userId: d.userId, ...conn });
    if (r.ok) {
      this.push.connected(deviceId);
      this.presence.touch(d.userId);
    }
    return r;
  }

  disconnect(deviceId, gatewayId, epoch) {
    const d = this.directory.devices.get(deviceId);
    const ok = this.gateways.disconnect(deviceId, gatewayId, epoch);
    if (d) this.presence.touch(d.userId);
    return ok;
  }

  isOnline(userId) {
    const u = this.directory.users.get(userId);
    if (!u) return false;
    for (const d of u.active) {
      const r = this.gateways.registry.lookup(d);
      if (r && this.gateways.gateways.get(r.gatewayId)?.alive) return true;
    }
    return false;
  }

  /**
   * Drops what is past its TTL. An expired inbox entry is re-linked out of
   * its device's chain (the next entry's prev skips it), so the device does
   * not wait forever for a message that will never come. Newest first: when
   * several neighbours expire in one sweep, each one hands its place to the
   * one before it, and the chain ends at the last entry that did not expire.
   * (A device's own sends are links of its chain too, but they have no entry
   * here; that case is healed on the device, see Device.poll.)
   */
  expire() {
    const now = this.clock.now();
    for (const e of this.inbox.expire(now).reverse()) {
      if (e.seq === null) continue;
      if (e.sharedBody || e.keyOnly) this.#keyNotDelivered(e);
      const next = this.inbox.nextInChain(e.userId, e.deviceId, e.conversationId, e.seq);
      if (next?.prev === e.seq) {
        next.prev = e.prev;
        next.expiredBefore = (next.expiredBefore ?? 0) + 1;
        this.stats.expiredRelinked++;
      } else if (!next) {
        const k = `${e.deviceId}|${e.conversationId}`;
        if (this.cursor.get(k) === e.seq) this.cursor.set(k, e.prev);
      }
    }
    this.media.expire(now);
    for (const [k, v] of this.dedupe) if (now - v.at > DEDUPE_TTL_MS) this.dedupe.delete(k);
    for (const [k, v] of this.receiptState) if (now - v.at > this.inbox.ttlMs) this.receiptState.delete(k);
  }

  /** A sender key never reached its device within the TTL: tell the sender to send it again with the next message. */
  #keyNotDelivered(e) {
    const sender = this.directory.devices.get(e.fromDevice);
    if (!e.own || !sender || sender.retired) return;
    this.#direct({ userId: e.from, deviceId: e.fromDevice, type: 'receipt', from: e.userId, fromDevice: e.deviceId, meta: { conversationId: e.conversationId, seqs: [], status: 'key-not-delivered' } });
  }

  /** Every byte the server stores that came from a client (for the plaintext scan). */
  *storedBytes() {
    yield* this.inbox.allBytes();
    yield* this.media.allBytes();
    for (const d of this.directory.devices.values()) yield Buffer.from(JSON.stringify({ ...d, tokenHash: undefined }));
  }
}
