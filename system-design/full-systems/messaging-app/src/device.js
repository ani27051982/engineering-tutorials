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
 *   Everything that needs the network (the sender's device list, a history
 *   blob) is fetched BEFORE an entry counts as delivered: a lost connection
 *   leaves the entry in the inbox for the next poll.
 * - Receipts, read state, disappearing timers, media keys, history sync to
 *   a newly linked device.
 *
 * Talks to the server through a transport (transport.js): in-process for
 * the scenarios and tests, HTTP for the real run.
 * @module device
 *
 * Author: Animesh Kumar Dubey
 */

import { b64, DecryptError, open, seal, sha256, sign, unb64 } from './crypto.js';
import { DeliveryBuffer } from './delivery.js';
import { Account, checkDeviceList, DeviceIdentity, PreKeys, registrationBytes, safetyNumber } from './identity.js';
import { OwnSenderKey, PeerSenderKey } from './senderkey.js';
import { RatchetSession, x3dhInitiate, x3dhRespond } from './session.js';
import { dmId } from './service.js';

const enc = (obj) => Buffer.from(JSON.stringify(obj));
const dec = (buf) => JSON.parse(buf.toString('utf8'));
const MIN_PREKEYS = 5;
const MAX_TIMER_SEC = 90 * 86_400;
const HISTORY = 'history'; // what binds a history pointer, as the conversation id binds a message

const validTimer = (sec) => Number.isInteger(sec) && sec >= 0 && sec <= MAX_TIMER_SEC;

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
    this.sending = new Map(); // conversationId -> the last queued send (one at a time per conversation)
    this.ready = []; // delivered, not yet returned by poll()
    this.history = new Map(); // entry id of a history pointer -> the decrypted pointer, null once done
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
    const proof = b64(sign(this.identity.signing.priv, registrationBytes(this.deviceId, list)));
    const r = await this.transport.register({ deviceList: list, deviceId: this.deviceId, ...this.prekeys.upload(), proof });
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
    const others = this.account.devices.filter((d) => d.deviceId !== companion.deviceId); // it is on the list already when this is a retry
    const list = this.account.signList([...others, { deviceId: companion.deviceId, ...companion.identity.public }]);
    await companion.#registerWith(list);
    this.lists.set(this.userId, list);
    return this.#sendHistory(companion.deviceId, historyPerConversation);
  }

  /** Unlinks one of our devices (the primary posts a list without it). */
  async unlink(deviceId) {
    const list = this.account.signList(this.account.devices.filter((d) => d.deviceId !== deviceId));
    const r = await this.transport.updateList(list); // first: a list the server never got would make it refuse every send of ours
    this.lists.set(this.userId, list);
    this.#dropDevice(this.userId, deviceId);
    return r;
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
    const body = await this.#encryptPairwise(this.userId, toDevice, enc({ k: 'history', blobId, key: b64(key), sha256: sha256(blob).toString('hex') }), HISTORY);
    if (!body) throw new Error(`${toDevice} is not registered`);
    await this.transport.sendDirect({ toDevice, body });
    return { conversations: archive.conversations.length, messages: archive.conversations.reduce((t, c) => t + c.messages.length, 0), bytes: blob.length };
  }

  // ---------------------------------------------------------------------------
  // trust: device lists, safety numbers
  // ---------------------------------------------------------------------------

  /**
   * Fetches and verifies a user's device list. First sight pins the
   * account key; a different key later is a safety number change. A list
   * with a lower version than the one we have is ignored: its signature is
   * genuine, but it may still name a device that was unlinked since.
   * @returns {Promise<object>} the verified list
   */
  async refreshUser(userId) {
    const list = await this.transport.deviceList(userId);
    const pin = this.pinned.get(userId);
    if (!checkDeviceList(list).ok) throw new TrustError(`device list of ${userId} is not validly signed`, userId);
    const known = this.lists.get(userId);
    if (known?.accountKey === list.accountKey && list.version < known.version) return known;
    if (pin && pin.accountKey !== list.accountKey) {
      const before = this.safetyNumberWith(userId);
      this.warnings.push({ kind: 'safety-number-changed', userId, at: this.clock.now(), verifiedBefore: pin.verified });
      if (pin.verified) {
        // A contact the user verified in person: stop until they look at the new number.
        this.blocked = this.blocked ?? new Set();
        this.blocked.add(userId);
      }
      this.pinned.set(userId, { accountKey: list.accountKey, verified: false, previousNumber: before });
      for (const d of known?.devices ?? []) this.#dropDevice(userId, d.deviceId);
    } else if (!pin) {
      this.pinned.set(userId, { accountKey: list.accountKey, verified: false });
    } else {
      const before = new Set((known?.devices ?? []).map((d) => d.deviceId));
      for (const d of list.devices) if (!before.has(d.deviceId) && userId !== this.userId) this.warnings.push({ kind: 'new-device', userId, deviceId: d.deviceId, at: this.clock.now() });
      const now = new Set(list.devices.map((d) => d.deviceId));
      for (const id of before) if (!now.has(id)) this.#dropDevice(userId, id);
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

  /**
   * A device is off its user's list: forget its sessions, and replace our
   * sender key in every group it was in. Whoever holds that device (a stolen
   * laptop) also holds our chain key and could go on reading.
   */
  #dropDevice(userId, deviceId) {
    this.sessions.delete(deviceId);
    this.oldSessions.delete(deviceId);
    for (const c of this.convs.values()) if (c.members.has(userId)) this.ownSenderKeys.delete(c.id);
  }

  #listEntry(userId, deviceId) {
    return this.lists.get(userId)?.devices.find((d) => d.deviceId === deviceId) ?? null;
  }

  // ---------------------------------------------------------------------------
  // pairwise encryption
  // ---------------------------------------------------------------------------

  /**
   * One pairwise ciphertext, bound to `context` (the conversation id).
   * @returns {Promise<string|null>} null when the server has no keys of this device: it is on the signed
   *   list but not registered (yet), so there is nobody to encrypt for
   */
  async #encryptPairwise(userId, deviceId, plaintext, context) {
    let s = this.sessions.get(deviceId);
    if (!s) {
      const entry = this.#listEntry(userId, deviceId);
      if (!entry) throw new TrustError(`${deviceId} is not on ${userId}'s signed device list`, userId);
      const { bundles } = await this.transport.bundles(userId, [deviceId]);
      const bundle = bundles.find((b) => b.deviceId === deviceId);
      if (!bundle && !this.sessions.has(deviceId)) return null;
      if (bundle && (bundle.ik !== entry.ik || bundle.sk !== entry.sk)) throw new TrustError(`bundle of ${deviceId} does not match the signed device list`, userId);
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
    const m = s.encrypt(plaintext, context);
    this.stats.encryptions++;
    return b64(enc({ x: s.pendingX3dh ?? null, h: m.header, c: m.c }));
  }

  /**
   * Fetches the sender's device list when we do not have the device on it.
   * A lost connection throws; anything else shows when the message is opened.
   */
  async #knowSender(fromUser, fromDevice) {
    if (this.#listEntry(fromUser, fromDevice)) return;
    try {
      await this.refreshUser(fromUser);
    } catch (err) {
      if (err.network) throw err;
    }
  }

  /** No network in here, and no `await`: entries are opened strictly in the order they are delivered. */
  #decryptPairwise(fromUser, fromDevice, body, context) {
    const msg = dec(unb64(body));
    const entry = this.#listEntry(fromUser, fromDevice);
    if (!entry) throw new DecryptError(`${fromDevice} is not on ${fromUser}'s signed device list`);
    // Two devices that write to each other for the first time at the same moment both start a
    // session (X3DH crosses in flight). Keep every session that can still decrypt, try them in
    // turn, and send with the one that last decrypted something: both sides converge on one.
    const current = this.sessions.get(fromDevice) ?? null;
    const old = this.oldSessions.get(fromDevice) ?? [];
    let candidates = [current, ...old].filter(Boolean);
    let usedPreKey = null;
    if (msg.x) {
      const known = candidates.find((x) => x.x3dhEk === msg.x.ek);
      if (known) candidates = [known];
      else {
        if (msg.x.ik !== entry.ik) throw new DecryptError('identity key does not match the signed device list');
        const r = x3dhRespond(this.identity, this.prekeys, msg.x);
        const fresh = RatchetSession.responder(r.sk, r.ad, r.ratchetKey, this.rand);
        fresh.x3dhEk = msg.x.ek;
        fresh.remoteIk = entry.ik;
        usedPreKey = r.opkId;
        candidates = [fresh];
      }
    }
    if (candidates.length === 0) throw new DecryptError('no session with this device');
    let pt = null;
    let used = null;
    let lastErr = null;
    for (const cand of candidates) {
      try {
        pt = cand.decrypt(msg.h, msg.c, context); // rolls back its own state on failure
        used = cand;
        break;
      } catch (err) {
        if (!(err instanceof DecryptError)) throw err;
        lastErr = err;
      }
    }
    if (!used) throw lastErr;
    if (usedPreKey !== null) this.prekeys.takeOneTime(usedPreKey); // only now: garbage must not burn it
    if (used !== current) {
      this.sessions.set(fromDevice, used);
      this.oldSessions.set(fromDevice, [current, ...old].filter((x) => x && x !== used).slice(0, 4));
      if (current) this.stats.sessionSwitches++;
    }
    used.pendingX3dh = null; // they answered: no need to repeat the X3DH header
    const content = dec(pt);
    if (content === null || typeof content !== 'object') throw new DecryptError('not a message');
    return content;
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
  async setTimer(conversationId, timerSec) {
    if (!validTimer(timerSec)) throw new RangeError('timerSec: 0 to 90 days in seconds');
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
   * Runs `fn` after every earlier send of this conversation is through. Two
   * sends at once could overtake each other on the way, and the first message
   * would then use a sender key that its readers only get with the second.
   */
  #inTurn(conversationId, fn) {
    const before = this.sending.get(conversationId) ?? Promise.resolve();
    const run = before.then(async () => {
      try {
        return await fn();
      } finally {
        if (this.sending.get(conversationId) === settled) this.sending.delete(conversationId);
      }
    });
    const settled = run.catch(() => {});
    this.sending.set(conversationId, settled);
    return run;
  }

  /**
   * Encrypts and sends any content; handles 409 (stale device lists or group
   * members) by refreshing and retrying, and a lost response by resending the
   * same envelope with the same client message id.
   * @returns {Promise<{seq: number, prev: number, deduped: boolean, clientMsgId: string, attempts: number}>}
   */
  sendContent(conversationId, content, { clientMsgId = this.#nextId(), pairwise = null } = {}) {
    return this.#inTurn(conversationId, () => this.#sendNow(conversationId, content, clientMsgId, pairwise));
  }

  async #sendNow(conversationId, content, clientMsgId, pairwise) {
    const c = this.conv(conversationId);
    if (c.left) throw new Error('you are no longer a member of this conversation');
    for (const u of c.members) if (this.blocked?.has(u)) throw new TrustError(`safety number with ${u} changed; verify it before sending`, u);
    for (const u of c.members) if (!this.lists.has(u)) await this.refreshUser(u);
    const isGroup = conversationId.startsWith('g:');
    const usePairwise = !isGroup || (pairwise ?? this.groupMode === 'pairwise');
    const skip = new Set(); // on a signed list, but the server does not know them as active
    let attempts = 0;
    for (;;) {
      attempts++;
      // A refresh after a 409 may have found a changed safety number of a verified contact.
      for (const u of c.members) if (this.blocked?.has(u)) throw new TrustError(`safety number with ${u} changed; verify it before sending`, u);
      const { env, own } = usePairwise ? await this.#pairwiseEnvelope(c, content, clientMsgId, skip) : await this.#groupEnvelope(c, content, clientMsgId, skip);
      let r;
      try {
        r = await this.#sendReliably(env);
      } catch (err) {
        if (err.status !== 409 || attempts >= 4) throw err;
        this.stats.retries409++;
        if (err.members) this.#catchUpMembers(c, err.members);
        const owners = new Set([...(err.missing ?? []), ...(err.extra ?? [])].map((d) => d.split('.')[0]));
        for (const u of owners) {
          await this.refreshUser(u);
          for (const d of err.missing ?? []) if (d.startsWith(`${u}.`) && !this.#listEntry(u, d)) throw new TrustError(`server asks for ${d}, which is not on ${u}'s signed device list`, u);
          for (const d of err.extra ?? []) if (this.#listEntry(u, d)) skip.add(d);
        }
        continue;
      }
      // Deduped: the server kept an earlier try, which may not have had a key for every device in this one.
      // The key goes out again with the next message then; whoever has it already ignores it.
      if (own && !r.deduped) for (const d of env.devices) own.distributedTo.add(d.deviceId);
      this.stats.sends++;
      this.stats.uploadBytes += (env.shared ? unb64(env.shared).length : 0) + env.devices.reduce((t, d) => t + (d.body ? unb64(d.body).length : 0), 0);
      const mine = { seq: r.seq, prev: r.prev, ownSend: true, content, serverTs: r.serverTs, from: this.userId, fromDevice: this.deviceId, recipientsAtSend: c.members.size - 1 };
      if (r.seq <= c.buffer.last) {
        // The answer to an earlier try was lost, and the conversation went on without it (see #healGaps).
        const { timerSec } = c;
        if (!c.messages.some((m) => m.seq === r.seq)) this.#deliver(c, mine);
        if (c.messages.some((m) => m.seq > r.seq && m.timer !== undefined)) c.timerSec = timerSec; // a newer timer stays
        c.messages.sort((a, b) => a.seq - b.seq);
      } else this.#deliverOwn(c, mine);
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

  async #pairwiseEnvelope(c, content, clientMsgId, skip) {
    const pt = enc(content);
    const devices = [];
    for (const r of this.#recipients(c)) {
      const body = skip.has(r.deviceId) ? null : await this.#encryptPairwise(r.userId, r.deviceId, pt, c.id);
      if (body) devices.push({ deviceId: r.deviceId, body });
    }
    return { env: { conversationId: c.id, clientMsgId, devices, ttlSec: c.timerSec || undefined }, own: null };
  }

  async #groupEnvelope(c, content, clientMsgId, skip) {
    let own = this.ownSenderKeys.get(c.id);
    if (!own) {
      own = new OwnSenderKey(c.id, this.rand);
      this.ownSenderKeys.set(c.id, own);
    }
    const dist = own.distribution();
    const devices = [];
    for (const r of this.#recipients(c)) {
      if (skip.has(r.deviceId)) continue;
      if (own.distributedTo.has(r.deviceId)) devices.push({ deviceId: r.deviceId });
      else {
        const body = await this.#encryptPairwise(r.userId, r.deviceId, enc({ k: 'skdm', dist }), c.id);
        if (!body) continue;
        devices.push({ deviceId: r.deviceId, body });
        this.stats.skdmSent++;
      }
    }
    const shared = b64(enc(own.encrypt(enc(content))));
    this.stats.encryptions++;
    return { env: { conversationId: c.id, clientMsgId, shared, devices, ttlSec: c.timerSec || undefined }, own };
  }

  /** Creates a group (this device's user is the admin). */
  createGroup(groupId, members) {
    return this.#inTurn(`g:${groupId}`, async () => {
      const r = await this.transport.createGroup({ groupId, members });
      const meta = { action: 'create', members: [...new Set([this.userId, ...members])].sort() };
      this.#deliverOwn(this.conv(r.conversationId), { seq: r.seq, prev: r.prev, type: 'system', meta, from: this.userId, serverTs: r.serverTs });
      return r.conversationId;
    });
  }

  /** Adds or removes members (admin). */
  changeMembers(groupId, change) {
    return this.#inTurn(`g:${groupId}`, async () => {
      const r = await this.transport.changeMembers(groupId, change);
      const meta = { action: 'members', add: change.add ?? [], remove: change.remove ?? [] };
      this.#deliverOwn(this.conv(r.conversationId), { seq: r.seq, prev: r.prev, type: 'system', meta, from: this.userId, serverTs: r.serverTs });
      return r;
    });
  }

  /** Our own message or group change got its seq. What was held behind it goes to the next poll(). */
  #deliverOwn(c, mine) {
    for (const d of c.buffer.offer(mine)) {
      const got = this.#deliver(c, d);
      if (d !== mine) this.ready.push(...got);
    }
  }

  // ---------------------------------------------------------------------------
  // receiving
  // ---------------------------------------------------------------------------

  /**
   * Fetches the inbox, delivers what is in order, acknowledges everything
   * it has safely stored (delivered, held for order, or a duplicate). When a
   * connection is lost half-way, what was handled is still acknowledged, the
   * rest stays in the inbox, and the call throws; the messages it had already
   * delivered are returned by the next call that gets through.
   * @param {{max?: number, wait?: number}} [o]
   * @returns {Promise<object[]>} the messages delivered since the last answer, in order
   */
  async poll({ max = 500, wait = 0 } = {}) {
    const heldBefore = new Map([...this.convs.values()].filter((c) => c.buffer.held).map((c) => [c, new Set(c.buffer.pending.keys())]));
    const entries = await this.transport.poll({ max, wait });
    const ack = [];
    let lost = null;
    for (const e of entries) {
      try {
        await this.#receive(e);
      } catch (err) {
        lost = err;
        break;
      }
      ack.push(e.id);
    }
    if (!lost && entries.length < Math.min(max, 100)) this.#healGaps(heldBefore);
    if (ack.length) await this.transport.ack(ack);
    if (lost) throw lost;
    // The server's count, not ours: keys that somebody fetched and never used are still in our hands.
    if ((this.transport.preKeyStock ?? this.prekeys.oneTime.size) < MIN_PREKEYS) await this.transport.uploadPreKeys({ oneTimePreKeys: this.prekeys.make(20) });
    return this.ready.splice(0);
  }

  async #receive(e) {
    this.stats.received++;
    if (e.type === 'receipt') this.#applyReceipt(e);
    else if (e.type === 'history') await this.#importHistory(e);
    else {
      const c = this.conv(e.conversationId);
      if (e.own && e.seq > c.buffer.last) await this.#knowSender(e.from, e.fromDevice);
      const before = c.buffer.stats.duplicates;
      for (const d of c.buffer.offer(e)) this.ready.push(...this.#deliver(c, d));
      if (c.buffer.stats.duplicates > before) this.stats.duplicatesDropped++;
    }
  }

  /**
   * Lets go of entries that wait for something that will never come. They
   * were held before this poll asked, and the server had nothing left that
   * closes the gap: the entry before them expired behind a message of our own
   * (which the server cannot relink), or it is a send of ours whose answer was
   * lost for good. A send still on its way may be the gap, so wait for it.
   */
  #healGaps(heldBefore) {
    for (const [c, seqs] of heldBefore) {
      for (let e = c.buffer.lowestHeld; e && seqs.has(e.seq) && !this.sending.has(c.id); e = c.buffer.lowestHeld) {
        for (const d of c.buffer.skipTo(e.prev)) this.ready.push(...this.#deliver(c, d));
      }
    }
  }

  #deliver(c, e) {
    if (e.type === 'system') {
      this.#applySystem(c, e);
      return [];
    }
    if (e.ownSend) return this.#record(c, e, e.content);
    let content = null;
    try {
      if (e.own) {
        const inner = this.#decryptPairwise(e.from, e.fromDevice, e.own, c.id);
        if (inner.k !== 'skdm') content = inner;
        else if (inner.dist?.groupId === c.id) this.#installSenderKey(e.fromDevice, inner.dist);
        else throw new DecryptError('sender key of another group');
      }
      if (e.shared) {
        const msg = dec(unb64(e.shared));
        const key = this.peerSenderKeys.get(`${c.id}|${e.fromDevice}`)?.get(msg.keyId);
        if (!key) throw new DecryptError('no sender key from this device (distribution message missing)');
        content = dec(key.decrypt(msg));
        if (content === null || typeof content !== 'object') throw new DecryptError('not a message');
      }
      if (content?.k === 'timer' && !validTimer(content.timerSec)) throw new DecryptError('not a valid timer');
    } catch (err) {
      // Nothing above touches the network, so whatever went wrong, these bytes will never open. Any
      // user can send us garbage (the server cannot look inside): note it and go on with the rest.
      this.stats.decryptFailures++;
      c.messages.push({ seq: e.seq, from: e.from, fromDevice: e.fromDevice, failed: err instanceof DecryptError ? err.message : 'malformed message', serverTs: e.serverTs });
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
    if (meta.action === 'create') this.#setMembers(c, meta.members);
    else {
      const remove = meta.remove ?? [];
      // The server sends the whole list; without it (our own change) work it out from what we have.
      this.#setMembers(c, meta.members ?? [...c.members, ...(meta.add ?? [])].filter((u) => !remove.includes(u)));
      // The sender keys of someone who left stay: when they are added again before they noticed, they go on with the same key.
    }
    c.messages.push({ seq: e.seq, from: e.from, system: meta, serverTs: e.serverTs });
  }

  /** The member list changed. When someone left, our sender key must not reach them again: rotate (lazily, on our next send). */
  #setMembers(c, members) {
    const now = new Set(members);
    if ([...c.members].some((u) => !now.has(u))) this.ownSenderKeys.delete(c.id);
    c.members = now;
    c.left = !now.has(this.userId);
  }

  /**
   * A 409 told us the group's members before we fetched the notice about the
   * change. The notice still comes, in order; until then the app gets a
   * warning, because the server alone keeps this list.
   */
  #catchUpMembers(c, members) {
    const added = members.filter((u) => !c.members.has(u));
    const removed = [...c.members].filter((u) => !members.includes(u));
    if (!added.length && !removed.length) return;
    this.#setMembers(c, members);
    this.warnings.push({ kind: 'members-changed', conversationId: c.id, added, removed, at: this.clock.now() });
  }

  #installSenderKey(fromDevice, dist) {
    const k = `${dist.groupId}|${fromDevice}`;
    if (!this.peerSenderKeys.has(k)) this.peerSenderKeys.set(k, new Map());
    const m = this.peerSenderKeys.get(k);
    if (!m.has(dist.keyId)) m.set(dist.keyId, new PeerSenderKey(dist));
  }

  #applyReceipt(e) {
    if (e.meta.status === 'key-not-delivered') {
      this.ownSenderKeys.get(e.meta.conversationId)?.distributedTo.delete(e.fromDevice);
      return;
    }
    const c = this.convs.get(e.meta.conversationId);
    if (!c) return;
    for (const s of e.meta.seqs) {
      const m = c.messages.find((x) => x.seq === s && x.from === this.userId && x.delivered);
      if (!m) continue;
      m.delivered.add(e.from);
      if (e.meta.status === 'read') m.read.add(e.from);
    }
  }

  /**
   * Imports the history a linking primary sent. The pointer opens only once
   * (its message key is deleted), so it is kept until the blob is here: a lost
   * connection throws and the next poll goes on with the kept pointer. History
   * that can never be read is noted and acknowledged, or it would stand in
   * front of every later message for ever.
   */
  async #importHistory(e) {
    if (this.history.get(e.id) === null) return; // done; only its ack was lost
    await this.#knowSender(e.from, e.fromDevice);
    let archive;
    try {
      const ptr = this.history.get(e.id) ?? this.#decryptPairwise(e.from, e.fromDevice, e.own, HISTORY);
      this.history.set(e.id, ptr);
      const blob = await this.transport.getMedia(ptr.blobId);
      if (sha256(blob).toString('hex') !== ptr.sha256) throw new DecryptError('history hash mismatch');
      archive = dec(open(unb64(ptr.key), blob));
    } catch (err) {
      if (err.network) throw err;
      this.history.set(e.id, null);
      this.stats.decryptFailures++;
      this.warnings.push({ kind: 'history-unreadable', reason: err.message, at: this.clock.now() });
      return;
    }
    this.history.set(e.id, null);
    for (const h of archive.conversations) {
      const c = this.conv(h.id);
      if (c.messages.length === 0) c.members = new Set(h.members);
      c.timerSec = c.timerSec || h.timerSec;
      const have = new Set(c.messages.map((m) => m.seq));
      const imported = h.messages.filter((m) => !have.has(m.seq)).map((m) => ({ ...m, imported: true }));
      c.messages = [...imported, ...c.messages].sort((a, b) => a.seq - b.seq);
      for (const d of c.buffer.skipTo(h.last)) this.ready.push(...this.#deliver(c, d));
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
    const read = c.messages.filter((m) => m.from !== this.userId && !m.system && !m.failed && !m.readSent);
    let sent = 0;
    // 1,000 at a time (the limit of the API), marked only once the server has them: a receipt lost
    // on the way is sent again next time.
    for (let i = 0; i < read.length; i += 1000) {
      const part = read.slice(i, i + 1000);
      if (this.readReceipts) sent += (await this.transport.markRead({ conversationId, seqs: part.map((m) => m.seq) })).sent;
      for (const m of part) m.readSent = true;
    }
    return { sent };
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
