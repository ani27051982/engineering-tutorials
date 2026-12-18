/**
 * The server's storage and placement pieces: the device-side delivery
 * buffer, per-device inboxes (shared bodies, acks, TTL, shard moves),
 * partitioning, push, presence and media.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { SimClock } from '../../src/clock.js';
import { DeliveryBuffer } from '../../src/delivery.js';
import { InboxStore } from '../../src/inbox.js';
import { MediaStore } from '../../src/media.js';
import { HashRing, ModuloPartitioner, movedFraction, skew } from '../../src/partitioning.js';
import { PresenceService } from '../../src/presence.js';
import { PushService, WAKE_FIELDS } from '../../src/push.js';
import { rand } from '../helpers.js';

describe('DeliveryBuffer (client side order and dedupe)', () => {
  it('holds an entry until the one before it (by the server prev link) has arrived', () => {
    const b = new DeliveryBuffer();
    assert.deepEqual(b.offer({ seq: 5, prev: 2 }), []);
    assert.equal(b.held, 1);
    assert.deepEqual(b.offer({ seq: 2, prev: 0 }).map((e) => e.seq), [2, 5]);
    assert.equal(b.held, 0);
  });

  it('drops duplicates (already delivered, or already held)', () => {
    const b = new DeliveryBuffer();
    b.offer({ seq: 3, prev: 1 });
    b.offer({ seq: 3, prev: 1 });
    b.offer({ seq: 1, prev: 0 });
    b.offer({ seq: 1, prev: 0 });
    assert.equal(b.stats.duplicates, 2);
    assert.equal(b.last, 3);
  });

  it('gaps in seq are normal: other devices of a group may have messages this device never gets', () => {
    const b = new DeliveryBuffer();
    assert.deepEqual(b.offer({ seq: 7, prev: 0 }).map((e) => e.seq), [7]);
    assert.deepEqual(b.offer({ seq: 12, prev: 7 }).map((e) => e.seq), [12]);
  });
});

describe('InboxStore', () => {
  const entry = (o) => ({ userId: 'bob', deviceId: 'bob.00000001', type: 'message', conversationId: 'dm:a:bob', seq: 1, prev: 0, serverTs: 0, ...o });

  it('entries wait until acked; a fetch without an ack returns them again', () => {
    const s = new InboxStore({ shards: 2 });
    s.append(entry({ own: Buffer.from('c1') }));
    s.append(entry({ seq: 2, prev: 1, own: Buffer.from('c2') }));
    const first = s.fetch('bob', 'bob.00000001');
    assert.equal(first.length, 2);
    assert.equal(s.fetch('bob', 'bob.00000001').length, 2, 'not removed by a fetch');
    assert.equal(s.ack('bob', 'bob.00000001', [first[0].id, 'nope']).length, 1);
    assert.equal(s.depthOf('bob', 'bob.00000001'), 1);
  });

  it('a group body is stored once and freed when the last recipient acks', () => {
    const s = new InboxStore({ shards: 2 });
    const body = s.putBody(Buffer.alloc(1000, 1));
    for (const d of ['a.00000001', 'b.00000001', 'c.00000001']) s.append(entry({ userId: d[0], deviceId: d, sharedBody: body }));
    assert.equal(s.stats.bodyBytes, 1000);
    for (const d of ['a.00000001', 'b.00000001']) s.ack(d[0], d, s.fetch(d[0], d).map((e) => e.id));
    assert.equal(s.bodies.size, 1);
    s.ack('c', 'c.00000001', s.fetch('c', 'c.00000001').map((e) => e.id));
    assert.equal(s.bodies.size, 0);
    assert.equal(s.stats.bodyBytes, 0);
  });

  it('entries past their TTL expire; nextInChain finds what follows', () => {
    const s = new InboxStore({ shards: 2, ttlMs: 1000 });
    s.append(entry({ own: Buffer.from('a'), ttlMs: 100 }));
    s.append(entry({ seq: 2, prev: 1, own: Buffer.from('b') }));
    assert.equal(s.expire(500).length, 1);
    assert.equal(s.nextInChain('bob', 'bob.00000001', 'dm:a:bob', 1).seq, 2);
  });

  it('adding a shard moves only the users the new shard owns, and every entry stays readable', () => {
    const s = new InboxStore({ shards: 4 });
    for (let i = 0; i < 500; i++) s.append(entry({ userId: `u${i}`, deviceId: `u${i}.00000001`, own: Buffer.from('x') }));
    const r = s.addShard();
    assert.ok(r.devicesMoved > 50 && r.devicesMoved < 160, `moved ${r.devicesMoved} of 500 (ideal 100)`);
    assert.equal(r.entriesTotal, 500);
    let readable = 0;
    for (let i = 0; i < 500; i++) readable += s.fetch(`u${i}`, `u${i}.00000001`).length;
    assert.equal(readable, 500);
  });
});

describe('partitioning', () => {
  const keys = Array.from({ length: 20_000 }, (_, i) => `user${i}`);
  it('a hash ring moves about 1/(n+1) of the keys when a shard is added; modulo moves most of them', () => {
    const ring = new HashRing(['s0', 's1', 's2', 's3', 's4', 's5', 's6', 's7']);
    const mod = new ModuloPartitioner(ring.shards);
    const ringMoved = movedFraction(ring, ring.with('s8'), keys);
    const modMoved = movedFraction(mod, mod.with('s8'), keys);
    assert.ok(ringMoved > 0.08 && ringMoved < 0.18, `ring moved ${ringMoved}`);
    assert.ok(modMoved > 0.8, `modulo moved ${modMoved}`);
  });

  it('vnodes keep the load even', () => {
    const ring = new HashRing(['s0', 's1', 's2', 's3']);
    const { maxOverMean } = skew(ring, keys.map((k) => [k, 1]));
    assert.ok(maxOverMean < 1.15, `max/mean ${maxOverMean}`);
  });
});

describe('push, presence, media', () => {
  it('a wake-up carries no content and at most one is pending per device', () => {
    const sent = [];
    const p = new PushService({ onWake: (d, payload) => sent.push(payload) });
    assert.equal(p.wake('bob.00000001'), true);
    assert.equal(p.wake('bob.00000001'), false);
    p.connected('bob.00000001');
    assert.equal(p.wake('bob.00000001'), true);
    assert.equal(sent.length, 2);
    for (const payload of sent) assert.deepEqual(Object.keys(payload).sort(), [...WAKE_FIELDS].sort());
    assert.equal(p.stats.coalesced, 1);
  });

  it('presence: contacts only by default, nobody hides it, and hiding your own hides theirs (reciprocity)', () => {
    const clock = new SimClock(0);
    const contacts = new Set(['bob>alice']);
    const pr = new PresenceService({ clock, isOnline: () => true, isContact: (owner, other) => contacts.has(`${owner}>${other}`) });
    pr.touch('bob');
    assert.equal(pr.view('alice', 'bob').visible, true);
    assert.equal(pr.view('carol', 'bob').visible, false);
    pr.setVisibility('bob', 'everyone');
    assert.equal(pr.view('carol', 'bob').visible, true);
    pr.setVisibility('carol', 'nobody');
    assert.equal(pr.view('carol', 'bob').visible, false, 'carol hides last seen, so carol cannot see others');
    pr.setVisibility('bob', 'nobody');
    assert.equal(pr.view('alice', 'bob').visible, false);
    assert.throws(() => pr.setVisibility('bob', 'friends'), /lastSeen/);
  });

  it('media: random ids, size limits, expiry', () => {
    const clock = new SimClock(0);
    const m = new MediaStore({ rand: rand('m'), clock, ttlMs: 1000 });
    const { blobId } = m.put(Buffer.from('ciphertext'));
    assert.match(blobId, /^m-[0-9a-f]{24}$/);
    assert.equal(m.get(blobId).toString(), 'ciphertext');
    assert.throws(() => m.put(Buffer.alloc(0)), /blob must be/);
    clock.run(1000);
    m.expire(clock.now());
    assert.equal(m.get(blobId), null);
  });
});
