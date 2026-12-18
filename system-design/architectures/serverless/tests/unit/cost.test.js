/**
 * The cost model and the capacity plan.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { capacityPlan, planAt } from '../../src/capacity.js';
import { breakEvenRps, containersFor, fleetMonthly, gbSeconds, memoryTuning, MONTH_SECONDS, PRICES, provisionedMonthly, serverlessMonthly, usageCost } from '../../src/cost.js';
import { API_PROFILE, FLEET_PROFILE, IO_PROFILE } from '../../scripts/scenarios.js';

describe('cost model', () => {
  it('bills GB-seconds as duration times memory', () => {
    assert.equal(gbSeconds(1000, 1024), 1);
    assert.equal(gbSeconds(100, 512), 0.05);
  });

  it('adds requests, duration and gateway requests', () => {
    const c = usageCost({ invocations: 1_000_000, gbSeconds: 100_000, gatewayRequests: 1_000_000 });
    assert.equal(c.requests, 0.2);
    assert.ok(Math.abs(c.duration - 1.66667) < 1e-4);
    assert.equal(c.gateway, PRICES.gatewayPerMillion);
  });

  it('grows serverless cost linearly with traffic and fleet cost in steps', () => {
    const a = serverlessMonthly(10, API_PROFILE);
    const b = serverlessMonthly(20, API_PROFILE);
    assert.ok(Math.abs(b - 2 * a) < 1e-6);
    assert.equal(containersFor(0.1, FLEET_PROFILE), 2, 'never fewer than the minimum');
    assert.ok(containersFor(1000, FLEET_PROFILE) > containersFor(100, FLEET_PROFILE));
  });

  it('finds the break-even where the fleet becomes cheaper, and it is lower for slow I/O-bound functions', () => {
    const be = breakEvenRps(API_PROFILE, FLEET_PROFILE);
    assert.ok(serverlessMonthly(be * 0.95, API_PROFILE) < fleetMonthly(be * 0.95, FLEET_PROFILE));
    assert.ok(serverlessMonthly(be * 1.05, API_PROFILE) > fleetMonthly(be * 1.05, FLEET_PROFILE));
    assert.ok(breakEvenRps(IO_PROFILE, FLEET_PROFILE) < be);
  });

  it('memory tuning: past a full vCPU, more memory costs more and is not faster', () => {
    const t = memoryTuning({ cpuMs: 100, ioMs: 0 });
    const at = (mb) => t.find((r) => r.memoryMb === mb);
    assert.equal(at(1769).durationMs, at(3008).durationMs);
    assert.ok(at(3008).costPerMillion > at(1769).costPerMillion);
    assert.ok(at(128).durationMs > at(1024).durationMs);
  });

  it('prices provisioned concurrency for every second it is configured', () => {
    const idle = provisionedMonthly(1, 1024);
    assert.ok(Math.abs(idle - MONTH_SECONDS * PRICES.provisionedGbSecond) < 1e-6);
  });
});

describe('capacity plan', () => {
  it('scales linearly with traffic and flags the default account limit', () => {
    const [x1, x10] = [planAt(1), planAt(10)];
    assert.ok(Math.abs(x10.peakRps - 10 * x1.peakRps) < 1);
    assert.ok(x10.spikeConcurrency > 9 * x1.spikeConcurrency);
    assert.equal(x1.overDefaultLimit, true);
    assert.ok(x1.dbConnectionsDirect > 10 * x1.dbConnectionsViaProxy);
  });

  it('gives 1x, 10x and 100x', () => {
    assert.deepEqual(capacityPlan().at.map((a) => a.multiplier), [1, 10, 100]);
  });
});
