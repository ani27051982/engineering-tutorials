/**
 * Unit tests: the discrete-event load simulation (src/simulation.js) on a
 * small workload: determinism, the safety invariants, and the effect each
 * design choice is supposed to have. The full-size run is pinned by
 * tests/regression/golden/load_test.json.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mulberry32 } from '../../src/errors.js';
import { CONFIGS, EventQueue, WORKLOAD, simulate, zipfSampler } from '../../src/simulation.js';

const SMALL = { ...WORKLOAD, users: 300, hotMembers: 80, uploadsPerSec: 40, durationSec: 8, failRackAtSec: 4, rebalanceAtSec: 2 };
const rows = Object.fromEntries(CONFIGS.map((c) => [c.name, simulate(c, SMALL)]));
const [poll, longPoll, followers, tuned] = CONFIGS.map((c) => rows[c.name]);

describe('simulation helpers', () => {
  it('EventQueue pops in time order, ties in insertion order', () => {
    const q = new EventQueue();
    for (const [t, id] of [[5, 'a'], [1, 'b'], [5, 'c'], [3, 'd']]) q.push(t, id);
    const out = [];
    while (q.size) out.push(q.pop().fn);
    assert.deepEqual(out, ['b', 'd', 'a', 'c']);
  });

  it('zipfSampler favours low ranks', () => {
    const sample = zipfSampler(100, 1, mulberry32(1));
    const counts = new Array(100).fill(0);
    for (let i = 0; i < 20_000; i++) counts[sample()]++;
    assert.ok(counts[0] > counts[9] && counts[9] > counts[99]);
  });
});

describe('simulation (small workload)', () => {
  it('is deterministic', () => {
    assert.deepEqual(simulate(CONFIGS[3], SMALL), tuned);
  });

  for (const c of CONFIGS) {
    it(`${c.name}: no lost or corrupted files, no orphan blocks, quotas add up, nothing left open`, () => {
      const r = rows[c.name];
      assert.equal(r.lostFiles, 0);
      assert.equal(r.corruptedFiles, 0);
      assert.equal(r.orphanBlocks, 0);
      assert.equal(r.quotaMismatches, 0);
      assert.equal(r.openSessions, 0);
      assert.ok(r.commits > 300);
      assert.ok(r.droppedTransfers > 0, 'drops were injected');
      assert.ok(r.fragmentsRepaired > 0, 'a rack failed and was repaired');
    });
  }

  it('long-poll cuts notify-to-pull latency by two orders of magnitude against 30 s polling', () => {
    assert.ok(poll.notifyToPullP50Ms > 100 * longPoll.notifyToPullP50Ms);
  });

  it('follower reads take load off the busiest primary', () => {
    assert.ok(followers.busiestNodeOpsPerSec < longPoll.busiestNodeOpsPerSec);
  });

  it('coalescing cuts journal reads, at the price of latency; rebalancing moves namespaces', () => {
    assert.ok(tuned.journalReadsPerSec < followers.journalReadsPerSec / 2);
    assert.ok(tuned.notifyToPullP50Ms > followers.notifyToPullP50Ms);
    assert.ok(tuned.namespacesMoved > 0);
  });

  it('polling every 30 s lets more edits race: at least as many conflicted copies', () => {
    assert.ok(poll.conflictedCopies >= tuned.conflictedCopies);
  });
});
