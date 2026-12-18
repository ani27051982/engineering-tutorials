/**
 * The client: one phone, laptop or tablet. Everything secret lives here.
 *
 * - Keys: its own identity keys and pre-keys (identity.js); the primary
 *   device also holds the account key and signs the device list.
 * - Trust: pins each contact's account key on first use, verifies every
 *   device list against it, warns when a safety number changes (and blocks
 *   sending to a contact the user marked as verified until they re-verify).
 * - Sessions: one Double Ratchet session per remote DEVICE (session.js),
 *   started from a pre-key bundle so the other side can be offline.
 * - Sending: 1:1 messages are encrypted once per recipient device,
 *   including the sender's own other devices (that is how they stay in
 *   sync). Group messages use a sender key (senderkey.js): one ciphertext
 *   for everyone, plus a pairwise distribution message to each device that
 *   does not have the key yet. When the server answers 409 (someone added
 *   or removed a device), the client refreshes those device lists, checks
 *   their signatures and tries again; it never encrypts to a device that
 *   is not on a correctly signed list.
 * - Receiving: inbox entries go through the delivery buffer (delivery.js),
 *   are decrypted in order, and are acknowledged so the server deletes them.
 * - Receipts, read state, disappearing timers, media keys, history sync to
 *   a newly linked device.
 *
 * Talks to the server through a transport (transport.js): in-process for
 * the scenarios and tests, HTTP for the real run.
 * @module device
 *
 * Author: Animesh Kumar Dubey
 */

import { b64, DecryptError, open, seal, sha256, unb64 } from './crypto.js';
import { DeliveryBuffer } from './delivery.js';
import { Account, checkDeviceList, DeviceIdentity, PreKeys, safetyNumber } from './identity.js';
import { OwnSenderKey, PeerSenderKey } from './senderkey.js';
import { RatchetSession, x3dhInitiate, x3dhRespond } from './session.js';
import { dmId } from './service.js';

const enc = (obj) => Buffer.from(JSON.stringify(obj));
const dec = (buf) => JSON.parse(buf.toString('utf8'));

/** Thrown when sending would trust a key the user has not accepted. */
export class TrustError extends Error {
  constructor(message, userId) {
    super(message);
    this.name = 'TrustError';
    this.userId = userId;
  }
}

export class Device {
  /**
   * @param {object} o
   * @param {string} o.userId
   * @param {(n: number) => Buffer} o.rand
   * @param {{now(): number}} o.clock
   * @param {object} o.transport see transport.js
   * @param {boolean} [o.primary] makes an account key (first device of the user)
   * @param {number} [o.preKeys] one-time pre-keys to upload
   * @param {'sender-keys'|'pairwise'} [o.groupMode]
   */
  constructor({ userId, rand, clock, transport, primary = false, preKeys = 20, groupMode = 'sender-keys' }) {
    Object.assign(this, { userId, rand, clock, transport, groupMode });
    this.deviceId = `${userId}.${rand(4).toString('hex')}`;
    this.identity = new DeviceIdentity(rand);
    this.prekeys = new PreKeys(this.identity, rand, preKeys);
    this.account = primary ? new Account(userId, rand) : null;
    this.sessions = new Map(); // deviceId -> the session we send with
    this.oldSessions = new Map(); // deviceId -> earlier sessions still able to decrypt (crossed first messages)
    this.pinned = new Map(); // userId -> {accountKey, verified}
    this.lists = new Map(); // userId -> verified device list
    this.warnings = [];
    this.convs = new Map();
    this.ownSenderKeys = new Map();
    this.peerSenderKeys = new Map(); // `${groupId}|${deviceId}` -> Map(keyId -> PeerSenderKey)
    this.counter = 0;
    this.readReceipts = true;
    this.stats = { encryptions: 0, uploadBytes: 0, sends: 0, retries409: 0, decryptFailures: 0, duplicatesDropped: 0, received: 0, skdmSent: 0, sessionSwitches: 0 };
  }

  // ---------------------------------------------------------------------------
  // registration and linking
  // ---------------------------------------------------------------------------

  /** Registers the primary device: signs a device list naming itself. */
  async register() {
    if (!this.account) throw new Error('only a primary device registers on its own; link companions with primary.link()');
    const list = this.account.signList([{ deviceId: this.deviceId, ...this.identity.public }]);
    return this.#registerWith(list);
  }

  async #registerWith(list) {
    const r = await this.transport.register({ deviceList: list, deviceId: this.deviceId, ...this.prekeys.upload() });
    this.transport.useToken?.(r.token, this.deviceId);
    this.pinned.set(this.userId, { accountKey: list.accountKey, verified: true });
    this.lists.set(this.userId, list);
    return r;
  }

  /**
   * Links a companion device (the QR-code step): the primary signs a new
   * device list with it, the companion registers, then the primary sends
   * it the recent history, end to end encrypted.
   * @param {Device} companion
   * @param {{historyPerConversation?: number}} [o]
   */
  async link(companion, { historyPerConversation = 100 } = {}) {
    if (!this.account) throw new Error('only the primary device links devices');
    const list = this.account.signList([...this.account.devices, { deviceId: companion.deviceId, ...companion.identity.public }]);
    await companion.#registerWith(list);
    this.lists.set(this.userId, list);
    return this.#sendHistory(companion.deviceId, historyPerConversation);
  }

  /** Unlinks one of our devices (the primary posts a list without it). */
  async unlink(deviceId) {
    const list = this.account.signList(this.account.devices.filter((d) => d.deviceId !== deviceId));
    this.lists.set(this.userId, list);
    this.#dropSessions(deviceId);
    return this.transport.updateList(list);
  }

  async #sendHistory(toDevice, perConversation) {
    const archive = { k: 'history', conversations: [] };
    for (const [id, c] of this.convs) {
      archive.conversations.push({
        id, members: [...c.members], timerSec: c.timerSec, last: c.buffer.last,
        messages: c.messages.filter((m) => !m.deleted).slice(-perConversation).map((m) => ({ seq: m.seq, from: m.from, text: m.text ?? null, media: m.media ?? null, sentAt: m.sentAt, serverTs: m.serverTs })),
      });
    }
    // Big: goes as an encrypted blob; the small pointer goes pairwise.
    const key = this.rand(32);
    const blob = seal(key, enc(archive));
    const { blobId } = await this.transport.uploadMedia(blob);
    const body = await this.#encryptPairwise(this.userId, toDevice, enc({ k: 'history', blobId, key: b64(key), sha256: sha256(blob).toString('hex') }));
    await this.transport.sendDirect({ toDevice, body });
    return { conversations: archive.conversations.length, messages: archive.conversations.reduce((t, c) => t + c.messages.length, 0), bytes: blob.length };
  }

  // ---------------------------------------------------------------------------
  // trust: device lists, safety numbers
  // ---------------------------------------------------------------------------

  /**
   * Fetches and verifies a user's device list. First sight pins the
   * account key; a different key later is a safety number change.
   * @returns {Promise<object>} the verified list
   */
  async refreshUser(userId) {
    const list = await this.transport.deviceList(userId);
    const pin = this.pinned.get(userId);
    if (!checkDeviceList(list).ok) throw new TrustError(`device list of ${userId} is not validly signed`, userId);
    if (pin && pin.accountKey !== list.accountKey) {
      const before = this.safetyNumberWith(userId);
      this.warnings.push({ kind: 'safety-number-changed', userId, at: this.clock.now(), verifiedBefore: pin.verified });
      if (pin.verified) {
        // A contact the user verified in person: stop until they look at the new number.
        this.blocked = this.blocked ?? new Set();
        this.blocked.add(userId);
      }
      this.pinned.set(userId, { accountKey: list.accountKey, verified: false, previousNumber: before });
      for (const d of this.lists.get(userId)?.devices ?? []) this.#dropSessions(d.deviceId);
    } else if (!pin) {
      this.pinned.set(userId, { accountKey: list.accountKey, verified: false });
    } else {
      const known = new Set((this.lists.get(userId)?.devices ?? []).map((d) => d.deviceId));
      for (const d of list.devices) if (!known.has(d.deviceId) && userId !== this.userId) this.warnings.push({ kind: 'new-device', userId, deviceId: d.deviceId, at: this.clock.now() });
      const now = new Set(list.devices.map((d) => d.deviceId));
      for (const id of known) if (!now.has(id)) this.#dropSessions(id);
    }
    this.lists.set(userId, list);
    return list;
  }

  /** The 60 digit number both users compare. */
  safetyNumberWith(userId) {
    const mine = this.pinned.get(this.userId);
    const theirs = this.pinned.get(userId);
    if (!mine || !theirs) return null;
    return safetyNumber({ userId: this.userId, accountKey: mine.accountKey }, { userId, accountKey: theirs.accountKey });
  }

  /** The user compared the numbers and they match. */
  markVerified(userId) {
    this.pinned.get(userId).verified = true;
    this.blocked?.delete(userId);
  }

  #dropSessions(deviceId) {
    this.sessions.delete(deviceId);
    this.oldSessions.delete(deviceId);
  }

  #listEntry(userId, deviceId) {
    return this.lists.get(userId)?.devices.find((d) => d.deviceId === deviceId) ?? null;
  }

  // ---------------------------------------------------------------------------
  // pairwise encryption
  // ---------------------------------------------------------------------------

  async #encryptPairwise(userId, deviceId, plaintext) {
    let s = this.sessions.get(deviceId);
    if (!s) {
      const entry = this.#listEntry(userId, deviceId);
      if (!entry) throw new TrustError(`${deviceId} is not on ${userId}'s signed device list`, userId);
      const { bundles } = await this.transport.bundles(userId, [deviceId]);
      const bundle = bundles.find((b) => b.deviceId === deviceId);
      if (!bundle || bundle.ik !== entry.ik || bundle.sk !== entry.sk) throw new TrustError(`bundle of ${deviceId} does not match the signed device list`, userId);
      // While we waited for the bundle, their first message may have arrived and started a
      // session: use that one (overwriting it would lose the only session that matches theirs).
      s = this.sessions.get(deviceId);
      if (!s) {
        const x = x3dhInitiate(this.identity, bundle, this.rand);
        s = RatchetSession.initiator(x.sk, x.ad, x.remoteRatchetKey, this.rand);
        s.pendingX3dh = x.header;
        s.remoteIk = entry.ik;
        this.sessions.set(deviceId, s);
      }
    }
    const m = s.encrypt(plaintext);
    this.stats.encryptions++;
    return b64(enc({ x: s.pendingX3dh ?? null, h: m.header, c: m.c }));
  }

  async #decryptPairwise(fromUser, fromDevice, body) {
    const msg = dec(unb64(body));
    let entry = this.#listEntry(fromUser, fromDevice);
    if (!entry) {
      await this.refreshUser(fromUser);
      entry = this.#listEntry(fromUser, fromDevice);
      if (!entry) throw new DecryptError(`${fromDevice} is not on ${fromUser}'s signed device list`);
    }
    // Two devices that write to each other for the first time at the same moment both start a
    // session (X3DH crosses in flight). Keep every session that can still decrypt, try them in
    // turn, and send with the one that last decrypted something: both sides converge on one.
    const current = this.sessions.get(fromDevice) ?? null;
    const old = this.oldSessions.get(fromDevice) ?? [];
    let candidates = [current, ...old].filter(Boolean);
    if (msg.x) {
      const known = candidates.find((x) => x.x3dhEk === msg.x.ek);
      if (known) candidates = [known];
      else {
        if (msg.x.ik !== entry.ik) throw new DecryptError('identity key does not match the signed device list');
        const r = x3dhRespond(this.identity, this.prekeys, msg.x);
        const fresh = RatchetSession.responder(r.sk, r.ad, r.ratchetKey, this.rand);
        fresh.x3dhEk = msg.x.ek;
        fresh.remoteIk = entry.ik;
        candidates = [fresh];
      }
    }
    if (candidates.length === 0) throw new DecryptError('no session with this device');
    let pt = null;
    let used = null;
    let lastErr = null;
    for (const cand of candidates) {
      try {
        pt = cand.decrypt(msg.h, msg.c); // rolls back its own state on failure
        used = cand;
        break;
      } catch (err) {
        if (!(err instanceof DecryptError)) throw err;
        lastErr = err;
      }
    }
    if (!used) throw lastErr;
    if (used !== current) {
      this.sessions.set(fromDevice, used);
      this.oldSessions.set(fromDevice, [current, ...old].filter((x) => x && x !== used).slice(0, 4));
      if (current) this.stats.sessionSwitches++;
    }
    used.pendingX3dh = null; // they answered: no need to repeat the X3DH header
    return dec(pt);
  }

  // ---------------------------------------------------------------------------
  // conversations
  // ---------------------------------------------------------------------------

  /** Local state of one conversation. */
  conv(conversationId) {
    let c = this.convs.get(conversationId);
    if (!c) {
      const m = /^dm:([^:]+):([^:]+)$/.exec(conversationId);
      c = { id: conversationId, buffer: new DeliveryBuffer(), messages: [], members: new Set(m ? [m[1], m[2]] : [this.userId]), timerSec: 0, left: false };
      this.convs.set(conversationId, c);
    }
    return c;
  }

  /** The 1:1 conversation id with another user. */
  dm(otherUserId) {
    return dmId(this.userId, otherUserId);
  }

  #recipients(c) {
    const out = [];
    for (const u of [...c.members].sort()) for (const d of this.lists.get(u)?.devices ?? []) if (d.deviceId !== this.deviceId) out.push({ userId: u, deviceId: d.deviceId });
    return out;
  }

  #nextId() {
    return `${this.deviceId}-${++this.counter}`;
  }

  /** Sends a text message. */
  sendText(conversationId, text, o = {}) {
    return this.sendContent(conversationId, { k: 'text', text, sentAt: this.clock.now() }, o);
  }

  /** Turns on (or off) disappearing messages for everyone, from the next seq. */
  setTimer(conversationId, timerSec) {
    return this.sendContent(conversationId, { k: 'timer', timerSec, sentAt: this.clock.now() });
  }

  /**
   * Encrypts a photo with a fresh key, uploads the ciphertext once, and
   * sends the key inside an end-to-end encrypted message.
   */
  async sendMedia(conversationId, bytes, { mime = 'image/jpeg', caption = '' } = {}) {
    const key = this.rand(32);
    const blob = seal(key, bytes);
    const { blobId } = await this.transport.uploadMedia(blob);
    this.stats.uploadBytes += blob.length;
    return this.sendContent(conversationId, { k: 'media', media: { blobId, key: b64(key), sha256: sha256(blob).toString('hex'), size: bytes.length, mime }, caption, sentAt: this.clock.now() });
  }

  /** Downloads, checks and decrypts the media of a received message. */
  async downloadMedia(media) {
    const blob = await this.transport.getMedia(media.blobId);
    if (sha256(blob).toString('hex') !== media.sha256) throw new DecryptError('media hash mismatch');
    return open(unb64(media.key), blob);
  }

  /**
   * Encrypts and sends any content; handles 409 (stale device lists) by
   * refreshing and retrying, and a lost response by resending the same
   * envelope with the same client message id.
   * @returns {Promise<{seq: number, prev: number, deduped: boolean, clientMsgId: string, attempts: number}>}
   */
  async sendContent(conversationId, content, { clientMsgId = this.#nextId(), pairwise = null } = {}) {
    const c = this.conv(conversationId);
    if (c.left) throw new Error('you are no longer a member of this conversation');
    for (const u of c.members) if (this.blocked?.has(u)) throw new TrustError(`safety number with ${u} changed; verify it before sending`, u);
    for (const u of c.members) if (!this.lists.has(u)) await this.refreshUser(u);
    const isGroup = conversationId.startsWith('g:');
    const usePairwise = !isGroup || (pairwise ?? this.groupMode === 'pairwise');
    let attempts = 0;
    for (;;) {
      attempts++;
      // A refresh after a 409 may have found a changed safety number of a verified contact.
      for (const u of c.members) if (this.blocked?.has(u)) throw new TrustError(`safety number with ${u} changed; verify it before sending`, u);
      const env = usePairwise ? await this.#pairwiseEnvelope(c, content, clientMsgId) : await this.#groupEnvelope(c, content, clientMsgId);
      let r;
      try {
        r = await this.#sendReliably(env);
      } catch (err) {
        if (err.status !== 409 || attempts >= 4) throw err;
        this.stats.retries409++;
        const owners = new Set([...(err.missing ?? []), ...(err.extra ?? [])].map((d) => d.split('.')[0]));
        for (const u of owners) {
          await this.refreshUser(u);
          for (const d of err.missing ?? []) if (d.startsWith(`${u}.`) && !this.#listEntry(u, d)) throw new TrustError(`server asks for ${d}, which is not on ${u}'s signed device list`, u);
        }
        continue;
      }
      if (!usePairwise) {
        const own = this.ownSenderKeys.get(conversationId);
        for (const d of env.devices) own.distributedTo.add(d.deviceId);
      }
      this.stats.sends++;
      this.stats.uploadBytes += (env.shared ? unb64(env.shared).length : 0) + env.devices.reduce((t, d) => t + (d.body ? unb64(d.body).length : 0), 0);
      for (const d of c.buffer.offer({ seq: r.seq, prev: r.prev, ownSend: true, content, serverTs: r.serverTs, from: this.userId, fromDevice: this.deviceId, recipientsAtSend: c.members.size - 1 })) await this.#deliver(c, d);
      return { ...r, clientMsgId, attempts };
    }
  }

  async #sendReliably(env) {
    for (let i = 0; ; i++) {
      try {
        return await this.transport.send(env);
      } catch (err) {
        // A network error after the server may have stored it: resend the SAME envelope.
        if (!err.network || i >= 4) throw err;
      }
    }
  }

  async #pairwiseEnvelope(c, content, clientMsgId) {
    const pt = enc(content);
    const devices = [];
    for (const r of this.#recipients(c)) devices.push({ deviceId: r.deviceId, body: await this.#encryptPairwise(r.userId, r.deviceId, pt) });
    return { conversationId: c.id, clientMsgId, devices, ttlSec: c.timerSec || undefined };
  }

  async #groupEnvelope(c, content, clientMsgId) {
    let own = this.ownSenderKeys.get(c.id);
    if (!own) {
      own = new OwnSenderKey(c.id, this.rand);
      this.ownSenderKeys.set(c.id, own);
    }
    const dist = own.distribution();
    const devices = [];
    for (const r of this.#recipients(c)) {
      if (own.distributedTo.has(r.deviceId)) devices.push({ deviceId: r.deviceId });
      else {
        devices.push({ deviceId: r.deviceId, body: await this.#encryptPairwise(r.userId, r.deviceId, enc({ k: 'skdm', dist })) });
        this.stats.skdmSent++;
      }
    }
    const shared = b64(enc(own.encrypt(enc(content))));
    this.stats.encryptions++;
    return { conversationId: c.id, clientMsgId, shared, devices, ttlSec: c.timerSec || undefined };
  }

  /** Creates a group (this device's user is the admin). */
  async createGroup(groupId, members) {
    const r = await this.transport.createGroup({ groupId, members });
    const c = this.conv(r.conversationId);
    for (const d of c.buffer.offer({ seq: r.seq, prev: r.prev, type: 'system', meta: { action: 'create', members: [...new Set([this.userId, ...members])].sort() }, from: this.userId, serverTs: r.serverTs })) await this.#deliver(c, d);
    return r.conversationId;
  }

  /** Adds or removes members (admin). */
  async changeMembers(groupId, change) {
    const r = await this.transport.changeMembers(groupId, change);
    const c = this.conv(r.conversationId);
    for (const d of c.buffer.offer({ seq: r.seq, prev: r.prev, type: 'system', meta: { action: 'members', add: change.add ?? [], remove: change.remove ?? [] }, from: this.userId, serverTs: r.serverTs })) await this.#deliver(c, d);
    return r;
  }

  // ---------------------------------------------------------------------------
  // receiving
  // ---------------------------------------------------------------------------

  /**
   * Fetches the inbox, delivers what is in order, acknowledges everything
   * it has safely stored (delivered, held for order, or a duplicate).
   * @param {{max?: number, wait?: number}} [o]
   * @returns {Promise<object[]>} messages delivered by this call, in order
   */
  async poll({ max = 500, wait = 0 } = {}) {
    const entries = await this.transport.poll({ max, wait });
    const out = [];
    const ack = [];
    for (const e of entries) {
      this.stats.received++;
      if (e.type === 'receipt') this.#applyReceipt(e);
      else if (e.type === 'history') await this.#importHistory(e);
      else {
        const c = this.conv(e.conversationId);
        const before = c.buffer.stats.duplicates;
        for (const d of c.buffer.offer(e)) out.push(...(await this.#deliver(c, d)));
        if (c.buffer.stats.duplicates > before) this.stats.duplicatesDropped++;
      }
      ack.push(e.id);
    }
    if (ack.length) await this.transport.ack(ack);
    if (this.prekeys.oneTime.size < 5) await this.transport.uploadPreKeys({ oneTimePreKeys: this.prekeys.make(20) });
    return out;
  }

  async #deliver(c, e) {
    if (e.type === 'system') {
      this.#applySystem(c, e);
      return [];
    }
    if (e.ownSend) return this.#record(c, e, e.content);
    let content = null;
    try {
      if (e.own) {
        const inner = await this.#decryptPairwise(e.from, e.fromDevice, e.own);
        if (inner.k === 'skdm') this.#installSenderKey(e.fromDevice, inner.dist);
        else content = inner;
      }
      if (e.shared) {
        const msg = dec(unb64(e.shared));
        const key = this.peerSenderKeys.get(`${c.id}|${e.fromDevice}`)?.get(msg.keyId);
        if (!key) throw new DecryptError('no sender key from this device (distribution message missing)');
        content = dec(key.decrypt(msg));
      }
    } catch (err) {
      if (!(err instanceof DecryptError) && !(err instanceof TrustError)) throw err;
      this.stats.decryptFailures++;
      c.messages.push({ seq: e.seq, from: e.from, fromDevice: e.fromDevice, failed: err.message, serverTs: e.serverTs });
      return [];
    }
    if (!content) return [];
    return this.#record(c, e, content);
  }

  #record(c, e, content) {
    if (content.k === 'timer') {
      c.timerSec = content.timerSec;
      c.messages.push({ seq: e.seq, from: e.from, timer: content.timerSec, serverTs: e.serverTs });
      return [];
    }
    const m = {
      seq: e.seq, from: e.from, fromDevice: e.fromDevice, text: content.text ?? null, media: content.media ?? null, caption: content.caption ?? null,
      sentAt: content.sentAt, serverTs: e.serverTs, deliveredAt: this.clock.now(),
      expiresAt: c.timerSec ? e.serverTs + c.timerSec * 1000 : null,
    };
    if (e.from === this.userId) Object.assign(m, { recipients: e.recipientsAtSend ?? c.members.size - 1, delivered: new Set(), read: new Set() });
    c.messages.push(m);
    return [{ conversationId: c.id, ...m }];
  }

  #applySystem(c, e) {
    const meta = e.meta;
    if (meta.action === 'create') c.members = new Set(meta.members);
    else {
      for (const u of meta.add ?? []) c.members.add(u);
      for (const u of meta.remove ?? []) c.members.delete(u);
      if ((meta.remove ?? []).length) {
        // A member left: our sender key must not reach them again. Rotate (lazily, on our next send).
        this.ownSenderKeys.delete(c.id);
        for (const k of [...this.peerSenderKeys.keys()]) if (k.startsWith(`${c.id}|`) && meta.remove.includes(k.split('|')[1].split('.')[0])) this.peerSenderKeys.delete(k);
      }
      if ((meta.remove ?? []).includes(this.userId)) c.left = true;
    }
    c.messages.push({ seq: e.seq, from: e.from, system: meta, serverTs: e.serverTs });
  }

  #installSenderKey(fromDevice, dist) {
    const k = `${dist.groupId}|${fromDevice}`;
    if (!this.peerSenderKeys.has(k)) this.peerSenderKeys.set(k, new Map());
    const m = this.peerSenderKeys.get(k);
    if (!m.has(dist.keyId)) m.set(dist.keyId, new PeerSenderKey(dist));
  }

  #applyReceipt(e) {
    const c = this.convs.get(e.meta.conversationId);
    if (!c) return;
    for (const s of e.meta.seqs) {
      const m = c.messages.find((x) => x.seq === s && x.from === this.userId && x.delivered);
      if (!m) continue;
      m.delivered.add(e.from);
      if (e.meta.status === 'read') m.read.add(e.from);
    }
  }

  async #importHistory(e) {
    const ptr = await this.#decryptPairwise(e.from, e.fromDevice, e.own);
    const blob = await this.transport.getMedia(ptr.blobId);
    if (sha256(blob).toString('hex') !== ptr.sha256) throw new DecryptError('history hash mismatch');
    const archive = dec(open(unb64(ptr.key), blob));
    for (const h of archive.conversations) {
      const c = this.conv(h.id);
      if (c.messages.length === 0) c.members = new Set(h.members);
      c.timerSec = c.timerSec || h.timerSec;
      const have = new Set(c.messages.map((m) => m.seq));
      const imported = h.messages.filter((m) => !have.has(m.seq)).map((m) => ({ ...m, imported: true }));
      c.messages = [...imported, ...c.messages].sort((a, b) => a.seq - b.seq);
      c.buffer.last = Math.max(c.buffer.last, h.last);
      c.buffer.drain();
    }
    this.historyImported = archive.conversations.reduce((t, x) => t + x.messages.length, 0);
  }

  /** Status of one of our messages: sent, delivered (to every recipient user) or read (by every one). */
  status(conversationId, seq) {
    const m = this.convs.get(conversationId)?.messages.find((x) => x.seq === seq && x.from === this.userId);
    if (!m || !m.delivered) return null;
    if (m.recipients > 0 && m.read.size >= m.recipients) return 'read';
    if (m.recipients > 0 && m.delivered.size >= m.recipients) return 'delivered';
    return 'sent';
  }

  /** Marks everything from others as read and sends read receipts (unless turned off). */
  async markRead(conversationId) {
    const c = this.convs.get(conversationId);
    if (!c) return { sent: 0 };
    const seqs = c.messages.filter((m) => m.from !== this.userId && !m.system && !m.failed && !m.readSent).map((m) => {
      m.readSent = true;
      return m.seq;
    });
    if (!seqs.length || !this.readReceipts) return { sent: 0 };
    return this.transport.markRead({ conversationId, seqs });
  }

  /** Deletes disappearing messages whose time is up; returns how many. */
  sweep() {
    const now = this.clock.now();
    let n = 0;
    for (const c of this.convs.values()) {
      const keep = [];
      for (const m of c.messages) {
        if (m.expiresAt !== null && m.expiresAt !== undefined && m.expiresAt <= now) n++;
        else keep.push(m);
      }
      c.messages = keep;
    }
    return n;
  }

  /** Delivered texts of a conversation (what the user sees). */
  texts(conversationId) {
    return (this.convs.get(conversationId)?.messages ?? []).filter((m) => m.text !== null && m.text !== undefined).map((m) => m.text);
  }
}
