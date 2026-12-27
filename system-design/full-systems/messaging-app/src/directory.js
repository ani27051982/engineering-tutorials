/**
 * The directory (key server): users, their signed device lists, each
 * device's public identity keys and pre-keys, and auth tokens.
 *
 * Tables (see the README's data model):
 *
 *   users(user_id PK, account_key, device_list_version, device_list_blob, read_receipts)
 *   devices(device_id PK, user_id, identity_key, signing_key, token_hash, registered_at, retired_at)
 *     index devices_by_user(user_id) WHERE retired_at IS NULL
 *   signed_prekeys(device_id, key_id, public, signature)     PK(device_id, key_id)
 *   one_time_prekeys(device_id, key_id, public)              PK(device_id, key_id), popped atomically
 *   contacts(owner_id, contact_id)                           PK(owner_id, contact_id)
 *
 * The server keeps public keys only. It checks a device list's signature
 * so garbage is refused, but the trust decision is the CLIENT's: it pins
 * the account key and verifies every list it gets against it.
 *
 * Signed lists are public, so holding one proves nothing. Registering a
 * device id again needs a signature by that device's own key, and a NEW
 * account key for an existing user (a reinstall) needs `ownerVerified`: a real
 * service checks the phone number at that point. This lesson sends no SMS, so
 * the HTTP API takes the token of one of the user's devices or an admin token
 * of your own (not the public default) instead. The FIRST registration of a free user id is open to anyone.
 *
 * `getBundles` hands out one one-time pre-key per device and deletes it
 * (pop, not read): a one-time key used twice would let a replayed first
 * message be accepted twice. When a device's stock is empty, the bundle
 * goes out without one and `prekeyFallback` counts it (an alert: that
 * device has not connected for a long time, or someone is draining keys).
 * @module directory
 *
 * Author: Animesh Kumar Dubey
 */

import { checkDeviceList, registrationBytes } from './identity.js';
import { sha256, unb64, usableX25519, verify } from './crypto.js';

export const USER_ID = /^[a-z0-9_]{1,32}$/;
export const DEVICE_ID = /^[a-z0-9_]{1,32}\.[0-9a-f]{8}$/;
export const MAX_ONE_TIME_PREKEYS = 200;

const preKeyOk = (k) => Number.isInteger(k?.id) && typeof k.pub === 'string' && usableX25519(unb64(k.pub));

export const fail = (status, message, extra = {}) => Object.assign(new Error(message), { status, ...extra });

export class Directory {
  /**
   * @param {object} o
   * @param {(n: number) => Buffer} o.rand
   * @param {{now(): number}} o.clock
   */
  constructor({ rand, clock }) {
    Object.assign(this, { rand, clock });
    this.users = new Map();
    this.devices = new Map();
    this.byToken = new Map();
    this.stats = { registered: 0, reinstalls: 0, bundlesServed: 0, prekeyFallback: 0, retired: 0 };
    this.onRetire = () => {};
  }

  /**
   * Registers a device with the signed device list that names it. A device
   * that registers again keeps the stock of one-time pre-keys it has here:
   * its upload would bring back keys that were handed out already.
   * @param {object} payload what the device sent; `proof` is its signature over `registrationBytes`
   *   (needed when the device id is registered already, e.g. a retry after a lost answer)
   * @param {{ownerVerified?: boolean}} [o] the caller made sure that this really is the user
   * @returns {{deviceId: string, token: string, reinstall: boolean, retired: string[]}}
   */
  register({ deviceList, deviceId, signedPreKey, oneTimePreKeys = [], proof }, { ownerVerified = false } = {}) {
    if (!deviceList || typeof deviceList.userId !== 'string' || !USER_ID.test(deviceList.userId)) throw fail(400, 'deviceList.userId: a user id like alice');
    if (typeof deviceId !== 'string' || !DEVICE_ID.test(deviceId)) throw fail(400, 'deviceId: like alice.0a1b2c3d');
    if (!deviceId.startsWith(`${deviceList.userId}.`)) throw fail(400, 'deviceId must start with the user id');
    if (!checkDeviceList(deviceList).ok) throw fail(400, 'deviceList: malformed or bad signature');
    const entry = deviceList.devices.find((d) => d.deviceId === deviceId);
    if (!entry) throw fail(400, 'deviceId is not on the signed device list');
    if (!signedPreKey || typeof signedPreKey.pub !== 'string' || typeof signedPreKey.sig !== 'string') throw fail(400, 'signedPreKey {id, pub, sig} required');
    if (!Array.isArray(oneTimePreKeys) || oneTimePreKeys.length > MAX_ONE_TIME_PREKEYS) throw fail(400, `oneTimePreKeys: up to ${MAX_ONE_TIME_PREKEYS}`);
    if (typeof entry.ik !== 'string' || typeof entry.sk !== 'string' || !usableX25519(unb64(entry.ik))) throw fail(400, 'deviceList: unusable identity key');
    this.#checkPreKeys(entry.sk, signedPreKey, oneTimePreKeys);
    this.#checkKeysUnchanged(deviceList);
    const existing = this.devices.get(deviceId);
    if (existing?.retired) throw fail(409, 'device id already used');
    if (existing && !verify(unb64(entry.sk), registrationBytes(deviceId, deviceList), unb64(proof ?? ''))) throw fail(409, 'device already registered (its own key must sign a new registration)');
    let user = this.users.get(deviceList.userId);
    let reinstall = false;
    const retired = [];
    if (user && user.accountKey !== deviceList.accountKey) {
      // A new account key: the user reinstalled (after re-verifying the phone number), or a stranger tries to be them.
      if (!ownerVerified) throw fail(403, 'this user exists: a new account key needs the token of one of their devices');
      reinstall = true;
      this.stats.reinstalls++;
      for (const d of user.active) retired.push(this.#retire(d));
      user.accountKey = deviceList.accountKey;
      user.listVersion = 0;
    } else if (user && deviceList.version < user.listVersion) {
      throw fail(409, 'stale device list version');
    }
    if (!user) {
      user = { userId: deviceList.userId, accountKey: deviceList.accountKey, listVersion: 0, list: null, active: new Set(), contacts: new Set(), readReceipts: true };
      this.users.set(user.userId, user);
    }
    user.list = deviceList;
    user.listVersion = deviceList.version;
    // Devices that are no longer on the list are unlinked.
    const named = new Set(deviceList.devices.map((d) => d.deviceId));
    for (const d of [...user.active]) if (!named.has(d)) retired.push(this.#retire(d));
    const token = this.rand(16).toString('hex');
    this.devices.set(deviceId, {
      deviceId, userId: user.userId, ik: entry.ik, sk: entry.sk, signedPreKey: { ...signedPreKey },
      oneTimePreKeys: existing?.oneTimePreKeys ?? oneTimePreKeys.map((k) => ({ ...k })), tokenHash: sha256(token).toString('hex'), registeredAt: this.clock.now(), retired: false,
    });
    if (existing) this.byToken.delete(existing.tokenHash);
    this.byToken.set(sha256(token).toString('hex'), deviceId);
    user.active.add(deviceId);
    if (!existing) this.stats.registered++;
    return { deviceId, token, reinstall, retired };
  }

  /** The primary posts a new list without a device: that device is unlinked. */
  updateList(byDeviceId, deviceList) {
    const by = this.device(byDeviceId);
    const user = this.users.get(by.userId);
    if (deviceList?.userId !== user.userId || deviceList.accountKey !== user.accountKey || !checkDeviceList(deviceList).ok) throw fail(400, 'deviceList: bad signature or wrong account');
    if (deviceList.version <= user.listVersion) throw fail(409, 'stale device list version');
    this.#checkKeysUnchanged(deviceList);
    const named = new Set(deviceList.devices.map((d) => d.deviceId));
    const retired = [];
    for (const d of [...user.active]) if (!named.has(d)) retired.push(this.#retire(d));
    user.list = deviceList;
    user.listVersion = deviceList.version;
    return { retired };
  }

  /**
   * A key that does not verify, or cannot be used, would make every sender
   * fail that has this device among its recipients: refuse it here.
   */
  #checkPreKeys(signingKey, signedPreKey, oneTimePreKeys) {
    if (signedPreKey && (!preKeyOk(signedPreKey) || !verify(unb64(signingKey), unb64(signedPreKey.pub), unb64(signedPreKey.sig)))) throw fail(400, 'signedPreKey: unusable key or bad signature');
    if (!oneTimePreKeys.every(preKeyOk)) throw fail(400, 'oneTimePreKeys: {id: integer, pub: X25519 key}');
  }

  /** A registered device keeps its identity keys on every later list. */
  #checkKeysUnchanged(deviceList) {
    for (const d of deviceList.devices) {
      const known = this.devices.get(d.deviceId);
      if (known && (known.ik !== d.ik || known.sk !== d.sk)) throw fail(409, `other identity keys for ${d.deviceId}`);
    }
  }

  #retire(deviceId) {
    const d = this.devices.get(deviceId);
    d.retired = true;
    this.users.get(d.userId).active.delete(deviceId);
    this.byToken.delete(d.tokenHash);
    this.stats.retired++;
    this.onRetire(d);
    return deviceId;
  }

  /** @returns {object} the device a bearer token belongs to */
  authenticate(token) {
    const id = typeof token === 'string' ? this.byToken.get(sha256(token).toString('hex')) : undefined;
    if (!id) throw fail(401, 'unknown or revoked token');
    return this.devices.get(id);
  }

  device(deviceId) {
    const d = this.devices.get(deviceId);
    if (!d || d.retired) throw fail(404, 'no such device');
    return d;
  }

  user(userId) {
    const u = typeof userId === 'string' ? this.users.get(userId) : undefined;
    if (!u) throw fail(404, 'no such user');
    return u;
  }

  /** Active device ids of a user. */
  activeDevices(userId) {
    return [...this.user(userId).active];
  }

  /** The signed device list (no pre-keys consumed). */
  deviceList(userId) {
    return this.user(userId).list;
  }

  /**
   * One pre-key bundle per active device (or per device in `only`); pops a
   * one-time pre-key from each.
   * @returns {{deviceList: object, bundles: object[]}}
   */
  bundles(userId, only = null) {
    const u = this.user(userId);
    const ids = [...u.active].filter((id) => only === null || only.includes(id));
    const bundles = ids.map((id) => {
      const d = this.devices.get(id);
      const oneTimePreKey = d.oneTimePreKeys.shift() ?? null;
      if (!oneTimePreKey) this.stats.prekeyFallback++;
      this.stats.bundlesServed++;
      return { userId: u.userId, deviceId: id, ik: d.ik, sk: d.sk, signedPreKey: d.signedPreKey, oneTimePreKey };
    });
    return { deviceList: u.list, bundles };
  }

  /** Tops up one-time pre-keys (and optionally replaces the signed pre-key). */
  uploadPreKeys(deviceId, { signedPreKey, oneTimePreKeys = [] }) {
    const d = this.device(deviceId);
    if (!Array.isArray(oneTimePreKeys) || d.oneTimePreKeys.length + oneTimePreKeys.length > MAX_ONE_TIME_PREKEYS) throw fail(400, `at most ${MAX_ONE_TIME_PREKEYS} one-time pre-keys stored`);
    this.#checkPreKeys(d.sk, signedPreKey, oneTimePreKeys);
    if (signedPreKey) d.signedPreKey = { ...signedPreKey };
    d.oneTimePreKeys.push(...oneTimePreKeys.map((k) => ({ ...k })));
    return { stored: d.oneTimePreKeys.length };
  }

  /** One-time pre-keys left for a device. */
  preKeyCount(deviceId) {
    return this.device(deviceId).oneTimePreKeys.length;
  }

  setContacts(userId, contacts) {
    this.user(userId).contacts = new Set(contacts.filter((c) => typeof c === 'string' && USER_ID.test(c)));
  }

  isContact(owner, other) {
    return this.users.get(owner)?.contacts.has(other) ?? false;
  }
}
