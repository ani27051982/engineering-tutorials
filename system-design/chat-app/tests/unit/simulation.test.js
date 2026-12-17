/**
 * Unit tests for the load simulation, on a small workload so they stay
 * fast. The full-size numbers are pinned by golden/load_test.json.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { CONFIGS, EventQueue, WORKLOAD, simulate } from '../../src/simulation.js';

const SMALL = { ...WORKLOAD, users: 300, directConversations: 300, smallGroups: 60, largeGroups: 1, largeGroupSize: 150, messagesPerSec: 200, durationSec: 6, crashAtSec: 2, restartAfterSec: 6 };
const byName = Object.fromEntries(CONFIGS.map((c) => [c.name, simulate(c, SMALL)]));

describe('EventQueue', () => {
  it('runs callbacks by time, and ties in scheduling order', () => {
    const q = new EventQueue();
    const out = [];
    q.at(5, () => out.push('b'));
    q.at(1, () => out.push('a'));
    q.at(5, () => out.push('c'));
    q.at(3, () => out.push('x'));
    for (let e = q.pop(); e; e = q.pop()) e.fn();
    assert.deepEqual(out, ['a', 'x', 'b', 'c']);
  });
});

describe('simulation', () => {
  it('loses nothing and delivers nothing twice in every configuration', () => {
    for (const r of Object.values(byName)) {
      assert.equal(r.lostMessages, 0, r.config);
      assert.equal(r.duplicatesToApp, 0, r.config);
      assert.equal(r.outOfOrder, 0, r.config);
      assert.equal(r.heldAtEnd, 0, r.config);
      assert.equal(r.unackedAtEnd, 0, r.config);
      assert.equal(r.storedEqualsTaps, true, r.config);
      assert.ok(r.expectedDeliveries > 5000);
    }
  });

  it('a gateway crash forces reconnects, failed pushes and retried sends, all absorbed', () => {
    const r = byName['crash, reconnect with full jitter'];
    assert.ok(r.reconnects > 50);
    assert.ok(r.routedToDeadGateway > 0);
    assert.ok(r.sendRetries > 0);
    assert.equal(byName['no crash'].reconnects, 0);
  });

  it('jitter flattens the reconnect storm', () => {
    const none = byName['crash, reconnect without jitter'];
    const full = byName['crash, reconnect with full jitter'];
    assert.ok(none.reconnectPeakPerSec > 5 * full.reconnectPeakPerSec, `${none.reconnectPeakPerSec} vs ${full.reconnectPeakPerSec}`);
    assert.ok(none.presenceReadsPeakPerSec > 3 * full.presenceReadsPeakPerSec);
  });

  it('fan-out on write for every group multiplies inbox writes', () => {
    assert.ok(byName['crash, jitter, fan-out on write for all'].inboxWritesPerSec > byName['crash, reconnect with full jitter'].inboxWritesPerSec * 1.3);
  });

  it('is deterministic', () => {
    assert.deepEqual(simulate(CONFIGS[1], SMALL), byName[CONFIGS[1].name]);
  });
});
