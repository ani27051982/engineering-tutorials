/**
 * Regression on the load-test results pinned in golden/load_test.json
 * (golden.test.js already checks that the simulation still produces them
 * exactly). Here: the safety invariants hold in every configuration, and
 * the comparisons the README draws from the table stay true.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { describe, it } from 'node:test';

const golden = JSON.parse(await readFile(new URL('./golden/load_test.json', import.meta.url), 'utf8'));
const byName = Object.fromEntries(golden.results.map((r) => [r.config, r]));
const [poll, longPoll, followers, tuned] = golden.results;

describe('load test (golden)', () => {
  it('covers four configurations', () => {
    assert.equal(golden.results.length, 4);
    assert.ok(byName['long-poll + follower reads']);
  });

  for (const r of golden.results) {
    it(`${r.config}: zero lost or corrupted files, zero orphan blocks, quotas exact`, () => {
      assert.equal(r.lostFiles, 0);
      assert.equal(r.corruptedFiles, 0);
      assert.equal(r.orphanBlocks, 0);
      assert.equal(r.quotaMismatches, 0);
      assert.equal(r.openSessions, 0);
      assert.ok(r.droppedTransfers > 0 && r.rackFailed, 'failures were injected');
    });
  }

  it('long-poll on the primaries alone overloads them: requests are shed and retried', () => {
    assert.ok(longPoll.shedPct > 5);
    assert.ok(longPoll.retries > 1000);
  });

  it('follower reads remove the shedding and lower sync latency', () => {
    assert.equal(followers.shedPct, 0);
    assert.ok(followers.notifyToPullP99Ms < longPoll.notifyToPullP99Ms);
  });

  it('coalescing and rebalancing cut journal reads and the hottest node, for higher latency', () => {
    assert.ok(tuned.journalReadsPerSec < followers.journalReadsPerSec / 2);
    assert.ok(tuned.busiestNodeOpsPerSec < followers.busiestNodeOpsPerSec / 2);
    assert.ok(tuned.shardLoadMaxOverMean < followers.shardLoadMaxOverMean);
    assert.ok(tuned.notifyToPullP50Ms > followers.notifyToPullP50Ms);
  });

  it('polling every 30 s is cheap but slow, and lets more edits conflict', () => {
    assert.ok(poll.notifyToPullP50Ms > 10_000);
    assert.ok(poll.conflictedCopies > tuned.conflictedCopies);
  });
});
