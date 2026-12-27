/**
 * The New Year's Eve simulation on a smaller workload (fast), the capacity
 * arithmetic, and /metrics wired to an in-process server.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { capacityAt, capacityPlan } from '../../src/capacity.js';
import { Registry } from '../../src/metrics.js';
import { attachServer, createMetrics } from '../../src/observability.js';
import { CONFIGS, runSim, WORKLOAD } from '../../src/simulation.js';
import { metricSum } from '../../scripts/http-load.js';
import { world } from '../helpers.js';

const SMALL = {
  ...WORKLOAD, users: 300, groups: { ...WORKLOAD.groups, count: 30, hot: 64 }, durationSec: 90, endSec: 400, offlineComeBackWithinSec: 200,
  rate: { ...WORKLOAD.rate, baseline: 4, spike: 30, holdSec: 20, decaySec: 20 }, crash: { gateway: 'gw-0', atSec: 40 },
};
const by = Object.fromEntries(CONFIGS.map((c) => [c.name, runSim(c, SMALL)]));

describe('simulation (small workload)', () => {
  it('every config delivers every message to every device exactly once and in order', () => {
    for (const r of Object.values(by)) {
      assert.equal(r.missing, 0, r.config);
      assert.equal(r.outOfOrder, 0, r.config);
      assert.equal(r.deliveries, r.expected, r.config);
      assert.equal(r.leftInInbox, 0, r.config);
      assert.equal(r.notConnectedAtEnd, 0, r.config);
      assert.ok(r.duplicatesDropped > 0, 'lost acks happened and were absorbed');
    }
  });

  it('pairwise group fan-out costs about 9x the encryptions of sender keys', () => {
    const sk = by['sender keys, healthy'];
    const pw = by['pairwise group fan-out'];
    assert.ok(pw.encryptionsPerMessage > 5 * sk.encryptionsPerMessage);
    assert.ok(pw.uploadMB > 2 * sk.uploadMB);
  });

  it('is deterministic: same seed, same numbers', () => {
    assert.deepEqual(runSim(CONFIGS[0], SMALL), by[CONFIGS[0].name]);
  });
});

describe('capacity plan', () => {
  it('10x and 100x scale linearly; 100x is 2 billion daily users', () => {
    const [one, ten, hundred] = capacityPlan().at;
    assert.equal(hundred.dailyActiveUsers, 2_000_000_000);
    assert.ok(Math.abs(ten.avgPerSec - one.avgPerSec * 10) <= 10);
    assert.ok(hundred.gateways > 90 * one.gateways);
    assert.equal(capacityAt(1).zoneLossMinReconnectSec, one.zoneLossMinReconnectSec);
  });
});

describe('/metrics', () => {
  it('counts what the server did', async () => {
    const w = world({ seed: 'metrics' });
    const reg = new Registry();
    attachServer(reg, createMetrics(reg), w.server);
    const [alice, bob] = [await w.user('alice'), await w.user('bob')];
    await alice.sendText(alice.dm('bob'), 'a');
    await alice.sendText(alice.dm('bob'), 'b');
    let text = reg.render();
    assert.equal(metricSum(text, 'messages_accepted_total'), 2);
    assert.equal(metricSum(text, 'inbox_entries'), 2);
    assert.equal(metricSum(text, 'push_wakeups_total'), 1);
    assert.equal(metricSum(text, 'push_wakeups_coalesced_total'), 1);
    w.clock.run(w.clock.now() + 1500);
    await bob.poll();
    text = reg.render();
    assert.equal(metricSum(text, 'inbox_entries_written_total', { type: 'message' }), 2);
    assert.equal(metricSum(text, 'message_delivery_seconds_count'), 2);
    assert.equal(metricSum(text, 'message_delivery_seconds_sum'), 3, 'both copies waited 1.5 s');
    assert.equal(metricSum(text, 'message_delivery_seconds_count', { online: 'false' }), 2, 'bob was not connected');
    assert.equal(metricSum(text, 'gateway_up'), 4);
    w.server.connect(bob.deviceId);
    await alice.sendText(alice.dm('bob'), 'c');
    await bob.poll();
    assert.equal(metricSum(reg.render(), 'message_delivery_seconds_count', { online: 'true' }), 1);
  });
});
