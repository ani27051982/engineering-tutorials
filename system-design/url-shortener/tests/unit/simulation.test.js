/**
 * Unit tests for the load simulation (a small workload, so it runs fast).
 * The full-size numbers are pinned by golden/load_test.json.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { CONFIGS, WORKLOAD, mulberry32, simulate, zipfSampler } from '../../src/simulation.js';

const SMALL = { ...WORKLOAD, links: 5_000, legitQps: 4_000, scanQps: 1_000, botIps: 20, wordlist: 300, durationSec: 2, shards: 4, cacheCapacity: 500 };

describe('simulation', () => {
  it('zipf sampling is skewed towards low ranks', () => {
    const sample = zipfSampler(1000, 1.0, mulberry32(1));
    const counts = new Array(1000).fill(0);
    for (let i = 0; i < 50_000; i++) counts[sample()]++;
    // P(rank 0) = 1 / H(1000) ≈ 13.4%
    assert.ok(counts[0] > 6000 && counts[0] < 7400, String(counts[0]));
    assert.ok(counts[0] > 5 * counts[9]);
  });

  it('an overloaded database sheds reads, and only served redirects count in the latency', async () => {
    // 6,000 reads/s for 12 nodes that manage 250/s each.
    const r = await simulate(CONFIGS[0], { ...SMALL, dbServiceMs: 4 });
    assert.ok(r.errors > 0, 'reads that would wait longer than the timeout are rejected');
    assert.ok(r.p50Ms > 10, `rejected requests (under 1 ms) must not pull the median down: ${r.p50Ms}`);
    assert.ok(r.p50Ms < 60, `nobody waits much longer than the 50 ms timeout: ${r.p50Ms}`);
  });

  it('is deterministic: the same seed gives the same numbers', async () => {
    assert.deepEqual(await simulate(CONFIGS[2], SMALL), await simulate(CONFIGS[2], SMALL));
  });

  it('each layer takes load off the database, and the IP limit only hits bots', async () => {
    const rows = [];
    for (const c of CONFIGS) rows.push(await simulate(c, SMALL));
    const [r0, r1, r2, r3] = rows;
    assert.ok(r0.dbReadsPerSec > r1.dbReadsPerSec, 'the cache absorbs hot links');
    assert.ok(r1.dbReadsPerSec > r2.dbReadsPerSec, 'the negative cache absorbs repeated probes');
    assert.ok(r2.dbReadsPerSec > r3.dbReadsPerSec, 'the IP limit stops most of the scan');
    assert.equal(r0.hitRatioPct, 0);
    assert.ok(r2.hitRatioPct > r1.hitRatioPct);
    assert.ok(r3.rateLimited > 0 && r3.rateLimited < r3.scan);
    assert.ok(r3.redirects >= r2.redirects, 'legitimate users (one request per IP) are never limited');
    for (const r of rows) {
      assert.equal(r.requests, r.legit + r.scan);
      assert.equal(r.requests, r.redirects + r.notFound + r.rateLimited + r.errors, 'every request is accounted for');
    }
  });
});
