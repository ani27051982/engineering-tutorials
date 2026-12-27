/**
 * The primitives (node:crypto): X25519, Ed25519, HKDF, AES-256-GCM, and the
 * identity helpers built on them (signed device lists, pre-keys, safety
 * numbers).
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DecryptError, dh, ed25519, open, seal, sign, verify, x25519 } from '../../src/crypto.js';
import { Account, checkDeviceList, DeviceIdentity, PreKeys, safetyNumber } from '../../src/identity.js';
import { rand } from '../helpers.js';

describe('primitives', () => {
  it('X25519 from the same seed gives the same key; both sides compute the same secret', () => {
    const r = rand('dh');
    const seed = r(32);
    const a = x25519(seed);
    const b = x25519(r(32));
    assert.deepEqual(x25519(seed).pub, a.pub);
    assert.equal(a.pub.length, 32);
    assert.deepEqual(dh(a.priv, b.pub), dh(b.priv, a.pub));
    assert.equal(dh(a.priv, b.pub).length, 32);
  });

  it('Ed25519 signatures verify, and fail for other data or another key', () => {
    const r = rand('sig');
    const k = ed25519(r(32));
    const other = ed25519(r(32));
    const s = sign(k.priv, Buffer.from('device list v1'));
    assert.equal(verify(k.pub, Buffer.from('device list v1'), s), true);
    assert.equal(verify(k.pub, Buffer.from('device list v2'), s), false);
    assert.equal(verify(other.pub, Buffer.from('device list v1'), s), false);
  });

  it('AES-GCM: open(seal(x)) is x; a flipped bit, another key or other associated data throws DecryptError', () => {
    const r = rand('gcm');
    const key = r(32);
    const sealed = seal(key, Buffer.from('hello'), Buffer.from('ad'));
    assert.equal(open(key, sealed, Buffer.from('ad')).toString(), 'hello');
    const bad = Buffer.from(sealed);
    bad[bad.length - 1] ^= 1;
    assert.throws(() => open(key, bad, Buffer.from('ad')), DecryptError);
    assert.throws(() => open(r(32), sealed, Buffer.from('ad')), DecryptError);
    assert.throws(() => open(key, sealed, Buffer.from('other')), DecryptError);
    assert.ok(!sealed.toString('latin1').includes('hello'));
  });
});

describe('identity: device lists, pre-keys, safety numbers', () => {
  const r = rand('id');
  const phone = new DeviceIdentity(r);
  const laptop = new DeviceIdentity(r);
  const account = new Account('alice', r);

  it('a device list signed by the account key verifies; any edit breaks it', () => {
    const list = account.signList([{ deviceId: 'alice.00000001', ...phone.public }]);
    assert.equal(checkDeviceList(list).ok, true);
    const ghost = { ...list, devices: [...list.devices, { deviceId: 'alice.0badc0de', ...laptop.public }] };
    assert.equal(checkDeviceList(ghost).ok, false);
  });

  it('a list signed by another account key fails against the pinned key', () => {
    const list = account.signList([{ deviceId: 'alice.00000001', ...phone.public }]);
    const impostor = new Account('alice', r).signList([{ deviceId: 'alice.00000001', ...phone.public }]);
    assert.equal(checkDeviceList(impostor).ok, true, 'valid on its own');
    assert.equal(checkDeviceList(impostor, list.accountKey).ok, false, 'but not the key we pinned');
  });

  it('a one-time pre-key can be taken once', () => {
    const pk = new PreKeys(phone, r, 3);
    const [id] = pk.oneTime.keys();
    assert.ok(pk.takeOneTime(id));
    assert.equal(pk.takeOneTime(id), null);
    assert.equal(pk.oneTime.size, 2);
  });

  it('the private halves of fetched but never used pre-keys are kept, up to 1,000', () => {
    const pk = new PreKeys(phone, r, 5);
    for (let i = 0; i < 60; i++) pk.make(20);
    assert.equal(pk.oneTime.size, 1_000);
    assert.equal(pk.oneTime.has(pk.nextId - 1), true, 'the oldest go first');
  });

  it('a list with a device twice, another user\'s device or a broken version is malformed, even when it is signed', () => {
    const d = (deviceId) => ({ deviceId, ...phone.public });
    for (const devices of [[d('alice.00000001'), d('alice.00000001')], [d('bob.00000001')], [{}]]) assert.equal(checkDeviceList(account.signList(devices)).reason, 'malformed');
    assert.equal(checkDeviceList({ ...account.signList([d('alice.00000001')]), version: 'x' }).reason, 'malformed');
    for (const list of [null, { devices: [null], sig: 'a', version: 1 }, { devices: 5 }]) assert.equal(checkDeviceList(list).ok, false);
  });

  it('safety numbers: 60 digits, the same from both sides, different after a new account key', () => {
    const a = { userId: 'alice', accountKey: account.signList([]).accountKey };
    const b = { userId: 'bob', accountKey: new Account('bob', r).signList([]).accountKey };
    const n = safetyNumber(a, b);
    assert.match(n, /^(\d{5} ){11}\d{5}$/);
    assert.equal(safetyNumber(b, a), n);
    const b2 = { userId: 'bob', accountKey: new Account('bob', r).signList([]).accountKey };
    assert.notEqual(safetyNumber(a, b2), n);
  });
});
