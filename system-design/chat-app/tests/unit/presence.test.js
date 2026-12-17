/**
 * Unit tests for presence.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { PresenceTracker } from '../../src/presence.js';

const T0 = Date.UTC(2026, 0, 1);
const tracker = (timeoutMs = 30_000) => {
  const clock = new ManualClock(T0);
  return { clock, p: new PresenceTracker({ clock, timeoutMs }) };
};

describe('PresenceTracker', () => {
  it('a user with no heartbeat is offline and never seen', () => {
    const { p } = tracker();
    assert.deepEqual(p.status('ana'), { user: 'ana', online: false, devices: 0, lastSeen: null });
  });

  it('reports the offline -> online transition once', () => {
    const { p, clock } = tracker();
    assert.equal(p.heartbeat('ana', 'phone'), true);
    clock.advance(5000);
    assert.equal(p.heartbeat('ana', 'phone'), false);
    assert.equal(p.heartbeat('ana', 'laptop'), false);
    assert.equal(p.status('ana').devices, 2);
  });

  it('goes offline exactly timeoutMs after the last heartbeat', () => {
    const { p, clock } = tracker(30_000);
    p.heartbeat('ana', 'phone');
    clock.advance(29_999);
    assert.equal(p.isOnline('ana'), true);
    assert.deepEqual(p.sweep(), []);
    clock.advance(1);
    assert.equal(p.isOnline('ana'), false);
    assert.deepEqual(p.sweep(), ['ana']);
    assert.deepEqual(p.sweep(), [], 'reported once');
    assert.equal(p.status('ana').lastSeen, new Date(T0).toISOString());
  });

  it('stays online while any device is alive', () => {
    const { p, clock } = tracker(30_000);
    p.heartbeat('ana', 'phone');
    clock.advance(20_000);
    p.heartbeat('ana', 'laptop');
    clock.advance(15_000);
    assert.deepEqual(p.sweep(), []);
    assert.equal(p.status('ana').devices, 1);
  });

  it('a clean disconnect is immediate', () => {
    const { p } = tracker();
    p.heartbeat('ana', 'phone');
    p.heartbeat('ana', 'laptop');
    assert.equal(p.disconnect('ana', 'phone'), false);
    assert.equal(p.disconnect('ana', 'laptop'), true);
    assert.equal(p.isOnline('ana'), false);
    assert.equal(p.disconnect('ana', 'laptop'), false);
  });

  it('rejects a non-positive timeout', () => {
    assert.throws(() => new PresenceTracker({ timeoutMs: 0 }), RangeError);
  });
});
