/**
 * Golden regression: every worked example and the load simulation must
 * give exactly the numbers in tests/regression/golden/*.json (same seed,
 * virtual clock). A change in behaviour shows up here as a diff; when the
 * change is intended, run `make golden` and review the JSON. The last tests
 * pin the claims the README makes about those numbers.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { describe, it } from 'node:test';
import { runAll } from '../../src/simulation.js';
import { SCENARIOS } from '../../scripts/scenarios.js';

const golden = async (name) => JSON.parse(await readFile(new URL(`golden/${name}.json`, import.meta.url), 'utf8'));
const plain = (v) => JSON.parse(JSON.stringify(v));

describe('worked examples match their golden files', () => {
  for (const [name, fn] of Object.entries(SCENARIOS)) {
    it(name, async () => {
      assert.deepEqual(plain(await fn()), await golden(name));
    });
  }
});

describe('load simulation matches tests/regression/golden/load_test.json', () => {
  it('4 configs, same seed, same numbers', async () => {
    assert.deepEqual(plain(runAll()), await golden('load_test'));
  });

  it('the headline claims of the README hold in the golden numbers', async () => {
    const g = await golden('load_test');
    const by = Object.fromEntries(g.results.map((r) => [r.config, r]));
    const healthy = by['sender keys, healthy'];
    const pairwise = by['pairwise group fan-out'];
    const fixed = by['gateway crash, fixed 1 s reconnect'];
    const jitter = by['gateway crash, full-jitter reconnect'];
    for (const r of g.results) {
      assert.equal(r.missing, 0, `${r.config}: every copy delivered`);
      assert.equal(r.outOfOrder, 0, `${r.config}: in order`);
      assert.equal(r.leftInInbox, 0);
      assert.ok(r.duplicatesDropped > 1000, 'lost acks were absorbed by the device');
      assert.equal(r.sendRetries, r.dedupedSends, 'every resend after a lost response was deduped');
    }
    assert.ok(healthy.onlineP99Ms < 500, 'online devices: p99 under half a second in the spike');
    assert.ok(pairwise.encryptionsPerMessage > 10 * healthy.encryptionsPerMessage);
    assert.ok(pairwise.uploadMB > 2.5 * healthy.uploadMB);
    assert.ok(pairwise.onlineP99Ms > 2 * healthy.onlineP99Ms, 'the sender uplink is the bottleneck of pairwise fan-out');
    assert.ok(fixed.handshakesRejected > 5 * jitter.handshakesRejected);
    assert.ok(fixed.reconnectP99Sec > 2 * jitter.reconnectP99Sec);
    assert.ok(fixed.crashDelayedP99Ms > 2 * jitter.crashDelayedP99Ms);
  });

  it('the worked examples show what the README says', async () => {
    const e = await golden('e2ee');
    assert.equal(e.serverView.plaintextFoundOnServer, 0);
    assert.equal(e.forwardSecrecy.pastMessage, 'cannot decrypt');
    assert.equal(e.forwardSecrecy.afterTwoTurns, 'cannot decrypt');
    assert.match(e.forwardSecrecy.afterOneTurn, /^read:/);
    assert.match(e.safetyNumber.sendToVerifiedContactBlocked, /verify it before sending/);
    const gr = await golden('groups');
    const big = gr.fanout.filter((f) => f.size === 1024);
    assert.ok(big.find((f) => f.mode === 'pairwise').messages[1].encryptions > 1000);
    assert.equal(big.find((f) => f.mode === 'sender-keys').messages[1].encryptions, 1);
    assert.equal(gr.rotation.removedMemberWithCiphertext, 'cannot decrypt');
    const gw = await golden('gateways');
    const storm = (debt, policy) => gw.storms.find((s) => s.refusalDebtSec === debt && s.policy === policy);
    assert.ok(storm(1, 'fixed').reconnected < storm(1, 'fixed').dropped / 2, 'fixed retries never recover when refusals pile up');
    assert.equal(storm(1, 'full-jitter').reconnected, storm(1, 'full-jitter').dropped);
    assert.ok(gw.shards.ringMoved < 0.2 && gw.shards.moduloMoved > 0.8);
    const c = await golden('capacity');
    assert.equal(c.at[2].dailyActiveUsers, 2_000_000_000);
  });
});
