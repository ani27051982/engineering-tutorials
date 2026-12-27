/**
 * Identity: who a user is, which devices speak for them, and the number two
 * people compare to know nobody is in the middle.
 *
 * Model (a teaching model in the spirit of published multi-device designs,
 * not any product's exact format):
 *
 * - Each USER has an ACCOUNT KEY (Ed25519), created on the first (primary)
 *   device. It never leaves that device.
 * - Each DEVICE has its own identity keys: an X25519 key for key agreement
 *   and an Ed25519 key for signing its pre-keys. Devices never share keys.
 * - The primary device signs the DEVICE LIST (user id, version, every
 *   device's public identity keys) with the account key. The server stores
 *   and serves the list but cannot change it: a sender verifies the
 *   signature against the account key it already trusts and refuses to
 *   encrypt to a device that is not on a valid list (a "ghost device"
 *   injected by a malicious or compromised server).
 * - The SAFETY NUMBER of two users is derived from their two account keys.
 *   Adding a device does not change it (the new device is vouched for by
 *   the account key); reinstalling (a new account key) does, and the other
 *   side shows a warning before sending.
 * @module identity
 *
 * Author: Animesh Kumar Dubey
 */

import crypto from 'node:crypto';
import { b64, ed25519, sign, unb64, verify, x25519 } from './crypto.js';

/** The bytes the account key signs: canonical JSON, devices sorted by id. */
export function deviceListBytes(list) {
  const devices = [...list.devices].sort((a, b) => (a.deviceId < b.deviceId ? -1 : 1)).map((d) => ({ deviceId: d.deviceId, ik: d.ik, sk: d.sk }));
  return Buffer.from(JSON.stringify({ userId: list.userId, version: list.version, accountKey: list.accountKey, devices }));
}

/** The account: lives on the primary device, signs device lists. */
export class Account {
  /**
   * @param {string} userId
   * @param {(n: number) => Buffer} rand
   */
  constructor(userId, rand) {
    this.userId = userId;
    this.key = ed25519(rand(32));
    this.version = 0;
    this.devices = [];
  }

  /** Signs a new list with one more (or one fewer) device. */
  signList(devices) {
    this.version++;
    this.devices = devices.map((d) => ({ deviceId: d.deviceId, ik: d.ik, sk: d.sk }));
    const list = { userId: this.userId, version: this.version, accountKey: b64(this.key.pub), devices: this.devices };
    return { ...list, sig: b64(sign(this.key.priv, deviceListBytes(list))) };
  }
}

/**
 * What a device signs to show that it holds the private keys behind its
 * entry on the list. The list itself proves nothing about who sends it: it
 * is public, everyone who writes to the user has a copy.
 */
export const registrationBytes = (deviceId, list) => Buffer.from(`register|${deviceId}|${list.sig}`);

const wellFormed = (list) => Array.isArray(list?.devices) && typeof list.sig === 'string' && Number.isSafeInteger(list.version) && list.version > 0
  && list.devices.every((d) => typeof d?.deviceId === 'string' && d.deviceId.startsWith(`${list.userId}.`))
  && new Set(list.devices.map((d) => d.deviceId)).size === list.devices.length;

/**
 * Checks a device list: well formed (every device once, all of this user),
 * signed by its own account key, and (when `pinnedAccountKey` is given) signed by the key we already trust.
 * @returns {{ok: boolean, reason?: string}}
 */
export function checkDeviceList(list, pinnedAccountKey = null) {
  if (!wellFormed(list)) return { ok: false, reason: 'malformed' };
  if (pinnedAccountKey !== null && list.accountKey !== pinnedAccountKey) return { ok: false, reason: 'account key changed' };
  if (!verify(unb64(list.accountKey), deviceListBytes(list), unb64(list.sig))) return { ok: false, reason: 'bad signature' };
  return { ok: true };
}

/** One device's long-term identity keys. */
export class DeviceIdentity {
  /** @param {(n: number) => Buffer} rand */
  constructor(rand) {
    this.dh = x25519(rand(32));
    this.signing = ed25519(rand(32));
  }

  /** The public part that goes on the device list. */
  get public() {
    return { ik: b64(this.dh.pub), sk: b64(this.signing.pub) };
  }
}

/**
 * Pre-keys of one device: one signed pre-key (rotated now and then) and a
 * stock of one-time pre-keys. The server hands out each one-time key once;
 * when the stock runs out it serves the bundle without one (still secure,
 * slightly weaker against replay of the first message), and the device
 * tops it up when it next connects.
 */
const MAX_PRIVATE_ONE_TIME = 1_000;

export class PreKeys {
  /**
   * @param {DeviceIdentity} identity
   * @param {(n: number) => Buffer} rand
   * @param {number} [count] one-time pre-keys to make now
   */
  constructor(identity, rand, count = 20) {
    this.identity = identity;
    this.rand = rand;
    this.nextId = 1;
    this.signed = new Map();
    this.oneTime = new Map();
    this.rotateSigned();
    this.make(count);
  }

  /** Makes a new signed pre-key; the old one is kept for late first messages. */
  rotateSigned() {
    const id = this.nextId++;
    const kp = x25519(this.rand(32));
    this.signed.set(id, { id, kp, sig: sign(this.identity.signing.priv, kp.pub) });
    this.currentSigned = id;
    return id;
  }

  /** Makes `count` one-time pre-keys; returns their public parts. */
  make(count) {
    const out = [];
    for (let i = 0; i < count; i++) {
      const id = this.nextId++;
      const kp = x25519(this.rand(32));
      this.oneTime.set(id, kp);
      out.push({ id, pub: b64(kp.pub) });
    }
    // Keys that somebody fetched and never used stay here (their first message may be late), but
    // not without a limit: someone who drains the stock again and again must not fill the phone.
    for (const id of this.oneTime.keys()) {
      if (this.oneTime.size <= MAX_PRIVATE_ONE_TIME) break;
      this.oneTime.delete(id);
    }
    return out;
  }

  /** What the device uploads: the signed pre-key and every one-time key. */
  upload() {
    const s = this.signed.get(this.currentSigned);
    return {
      signedPreKey: { id: s.id, pub: b64(s.kp.pub), sig: b64(s.sig) },
      oneTimePreKeys: [...this.oneTime].map(([id, kp]) => ({ id, pub: b64(kp.pub) })),
    };
  }

  /** Uses a one-time key once and deletes it (it must never decrypt twice). */
  takeOneTime(id) {
    const kp = this.oneTime.get(id);
    this.oneTime.delete(id);
    return kp ?? null;
  }
}

/**
 * The safety number of two users: 60 digits in 12 groups of 5, the same on
 * both phones. Each side contributes 30 digits from an iterated SHA-512 of
 * its account key and user id; the halves are sorted so both phones agree.
 * (Signal publishes a similar construction with more iterations; this one
 * uses 1,024 to keep tests fast.)
 * @param {{userId: string, accountKey: string}} a
 * @param {{userId: string, accountKey: string}} b
 * @returns {string}
 */
export function safetyNumber(a, b) {
  const half = ({ userId, accountKey }) => {
    let h = Buffer.concat([Buffer.from([0, 0]), unb64(accountKey), Buffer.from(userId)]);
    for (let i = 0; i < 1024; i++) h = crypto.createHash('sha512').update(Buffer.concat([h, unb64(accountKey)])).digest();
    let digits = '';
    for (let i = 0; i < 6; i++) digits += String(h.readUIntBE(i * 5, 5) % 100_000).padStart(5, '0');
    return digits;
  };
  const halves = [half(a), half(b)].sort();
  return (halves[0] + halves[1]).match(/.{5}/g).join(' ');
}
