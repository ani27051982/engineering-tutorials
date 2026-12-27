/**
 * X3DH and the (simplified) double ratchet: agreement, out-of-order
 * messages, replays, tampering, forward secrecy and break-in recovery;
 * sender keys for groups.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { b64, DecryptError } from '../../src/crypto.js';
import { DeviceIdentity, PreKeys } from '../../src/identity.js';
import { OwnSenderKey, PeerSenderKey } from '../../src/senderkey.js';
import { MAX_SKIP, RatchetSession, x3dhInitiate, x3dhRespond } from '../../src/session.js';
import { rand } from '../helpers.js';

/** Alice starts a session from Bob's bundle; Bob answers from Alice's first header. */
function pair(seed = 's', { withOneTime = true } = {}) {
  const r = rand(seed);
  const alice = new DeviceIdentity(r);
  const bob = new DeviceIdentity(r);
  const prekeys = new PreKeys(bob, r, 2);
  const up = prekeys.upload();
  const bundle = { ik: bob.public.ik, sk: bob.public.sk, signedPreKey: up.signedPreKey, oneTimePreKey: withOneTime ? up.oneTimePreKeys[0] : null };
  const x = x3dhInitiate(alice, bundle, r);
  const a = RatchetSession.initiator(x.sk, x.ad, x.remoteRatchetKey, r);
  const y = x3dhRespond(bob, prekeys, x.header);
  if (y.opkId !== null) prekeys.takeOneTime(y.opkId); // as the device does once the first message opened
  const b = RatchetSession.responder(y.sk, y.ad, y.ratchetKey, r);
  return { a, b, x, y, prekeys, r };
}
const txt = (s) => Buffer.from(s);
const send = (s, text) => s.encrypt(txt(text));
const read = (s, m) => s.decrypt(m.header, m.c).toString();

describe('X3DH', () => {
  it('both sides derive the same secret, with or without a one-time pre-key', () => {
    for (const withOneTime of [true, false]) {
      const { x, y } = pair(`x${withOneTime}`, { withOneTime });
      assert.deepEqual(x.sk, y.sk);
      assert.deepEqual(x.ad, y.ad);
      assert.equal(x.header.opkId === null, !withOneTime);
    }
  });

  it('a bundle whose signed pre-key signature does not verify is refused', () => {
    const r = rand('forged');
    const alice = new DeviceIdentity(r);
    const bob = new DeviceIdentity(r);
    const up = new PreKeys(bob, r, 1).upload();
    const forged = { ...up.signedPreKey, pub: b64(r(32)) };
    assert.throws(() => x3dhInitiate(alice, { ik: bob.public.ik, sk: bob.public.sk, signedPreKey: forged, oneTimePreKey: null }, r), /signed pre-key/);
  });

  it('replaying the first message cannot reuse the one-time pre-key', () => {
    const { x, prekeys } = pair('replay');
    const r = rand('other');
    assert.throws(() => x3dhRespond(new DeviceIdentity(r), prekeys, x.header), DecryptError);
  });
});

describe('double ratchet', () => {
  it('ping-pong, with a DH step on every change of direction', () => {
    const { a, b } = pair();
    assert.equal(read(b, send(a, 'hi')), 'hi');
    assert.equal(read(a, send(b, 'hello')), 'hello');
    assert.equal(read(b, send(a, 'how are you')), 'how are you');
    assert.ok(b.stats.dhSteps >= 1 && a.stats.dhSteps >= 1);
  });

  it('out of order within a chain and across chains (skipped message keys)', () => {
    const { a, b } = pair('ooo');
    const m1 = send(a, 'one');
    const m2 = send(a, 'two');
    const m3 = send(a, 'three');
    assert.equal(read(b, m3), 'three');
    assert.equal(read(b, m1), 'one');
    assert.equal(read(a, send(b, 'reply')), 'reply');
    assert.equal(read(b, m2), 'two', 'an old chain key kept for a late message');
  });

  it('the same message cannot be decrypted twice (its key is deleted after use)', () => {
    const { a, b } = pair('dup');
    const m = send(a, 'once');
    assert.equal(read(b, m), 'once');
    assert.throws(() => read(b, m), DecryptError);
  });

  it('a tampered ciphertext fails and leaves the session usable', () => {
    const { a, b } = pair('tamper');
    const m = send(a, 'real');
    const raw = Buffer.from(m.c, 'base64');
    raw[0] ^= 1;
    const bad = { ...m, c: b64(raw) };
    assert.throws(() => read(b, bad), DecryptError);
    assert.equal(read(b, m), 'real');
    assert.equal(read(b, send(a, 'next')), 'next');
  });

  it(`refuses to skip more than ${MAX_SKIP} messages`, () => {
    const { a, b } = pair('skip');
    for (let i = 0; i <= MAX_SKIP; i++) send(a, 'x');
    assert.throws(() => read(b, send(a, 'far')), DecryptError);
  });

  it('forward secrecy: a stolen state cannot decrypt messages already received', () => {
    const { a, b } = pair('fs');
    const m = send(a, 'past');
    read(b, m);
    const stolen = b.steal();
    assert.throws(() => read(stolen, m), DecryptError);
  });

  it('break-in recovery: after two turns of the conversation the thief is locked out', () => {
    const { a, b } = pair('pcs');
    read(b, send(a, 'hi'));
    const stolen = b.steal();
    const sameChain = send(a, 'same chain');
    assert.equal(read(stolen.steal(), sameChain), 'same chain', 'the current chain is exposed');
    read(b, sameChain);
    read(a, send(b, 'turn 1'));
    const afterOne = send(a, 'after one turn');
    assert.equal(read(stolen.steal(), afterOne), 'after one turn', "Bob's next ratchet key was in the stolen state");
    read(b, afterOne);
    read(a, send(b, 'turn 2'));
    const afterTwo = send(a, 'after two turns');
    assert.throws(() => read(stolen.steal(), afterTwo), DecryptError);
    assert.equal(read(b, afterTwo), 'after two turns');
  });
});

describe('sender keys', () => {
  it('one encryption for the whole group; every member decrypts; old keys cannot read a rotated chain', () => {
    const r = rand('sk');
    const own = new OwnSenderKey('g:party', r);
    const peer = new PeerSenderKey(own.distribution());
    const m1 = own.encrypt(txt('one'));
    const m2 = own.encrypt(txt('two'));
    assert.equal(peer.decrypt(m2).toString(), 'two');
    assert.equal(peer.decrypt(m1).toString(), 'one', 'out of order within the chain');
    assert.throws(() => peer.decrypt(m1), DecryptError, 'and never twice');
    const rotated = new OwnSenderKey('g:party', r);
    assert.throws(() => peer.decrypt(rotated.encrypt(txt('new'))), DecryptError);
  });

  it('keeps a bounded number of skipped message keys, however far a member jumps ahead', () => {
    const own = new OwnSenderKey('g:party', rand('jump'));
    const peer = new PeerSenderKey(own.distribution());
    for (let jump = 0; jump < 3; jump++) {
      for (let i = 0; i < 1_500; i++) own.encrypt(txt('never sent'));
      assert.equal(peer.decrypt(own.encrypt(txt('hi'))).toString(), 'hi');
    }
    assert.equal(peer.skipped.size, 2_000);
  });

  it('a member who joins later gets the chain from its current position, not the past', () => {
    const r = rand('late');
    const own = new OwnSenderKey('g:party', r);
    const before = own.encrypt(txt('before'));
    const late = new PeerSenderKey(own.distribution());
    assert.throws(() => late.decrypt(before), DecryptError);
    assert.equal(late.decrypt(own.encrypt(txt('after'))).toString(), 'after');
  });

  it('a forged signature (another member impersonating the sender) is refused', () => {
    const r = rand('forge');
    const own = new OwnSenderKey('g:party', r);
    const peer = new PeerSenderKey(own.distribution());
    const m = own.encrypt(txt('real'));
    const forged = { ...m, s: b64(r(64)) };
    assert.throws(() => peer.decrypt(forged), /signature/);
  });
});
