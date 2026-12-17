/**
 * Observability over real HTTP: GET /metrics per backend and per route,
 * structured logs that carry the request id, and a short load run whose
 * numbers must add up.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { startStack } from '../../src/index.js';
import { createLogger } from '../../src/log.js';
import { httpLoad, metricSum } from '../../scripts/http-load.js';

describe('metrics and logs over HTTP', () => {
  let s;
  const lines = [];
  before(async () => {
    s = await startStack({ port: 0, logger: createLogger({ sink: (l) => lines.push(JSON.parse(l)) }) });
  });
  after(async () => {
    await s.close();
  });

  it('GET /metrics is Prometheus text with per-backend and per-route series', async () => {
    for (let i = 1; i <= 30; i++) await fetch(`${s.url}/orders/o-${String(i).padStart(7, '0')}`, { headers: { 'x-user-id': `user${i}` } });
    await fetch(`${s.url}/customers/c-00001`);
    const res = await fetch(`${s.url}/metrics`);
    assert.match(res.headers.get('content-type'), /^text\/plain; version=0\.0\.4/);
    const text = await res.text();
    const legacy = metricSum(text, 'facade_requests_total', { route: 'orders_get', backend: 'legacy' });
    const fresh = metricSum(text, 'facade_requests_total', { route: 'orders_get', backend: 'new' });
    assert.equal(legacy + fresh, 30);
    assert.ok(fresh >= 1, 'the 10% canary got some of 30 users');
    assert.equal(metricSum(text, 'facade_requests_total', { route: 'customers_get', backend: 'legacy' }), 1);
    for (const name of ['facade_backend_duration_seconds_bucket', 'facade_added_latency_seconds_bucket', 'shadow_requests_total', 'facade_rule_version', 'facade_route_percent', 'migration_cdc_lag_events', 'migration_drift_keys', 'facade_pool_connections_opened_total']) {
      assert.ok(text.includes(name), `${name} is exported`);
    }
    assert.equal(metricSum(text, 'facade_route_percent', { route: 'orders_get' }), 10);
    assert.ok(metricSum(text, 'http_requests_total', { handler: 'public', status: '200' }) >= 31);
    assert.doesNotMatch(text, /o-\d{7}|c-\d{5}/, 'no ids in label values');
  });

  it('every request is logged once with its request id, which the client gets back', async () => {
    const res = await fetch(`${s.url}/orders/o-0000003`, { headers: { 'x-request-id': 'trace-abc-1' } });
    assert.equal(res.headers.get('x-request-id'), 'trace-abc-1');
    const mine = lines.filter((l) => l.requestId === 'trace-abc-1');
    assert.equal(mine.length, 1);
    assert.deepEqual([mine[0].msg, mine[0].route, mine[0].status], ['request', 'orders_get', 200]);
    assert.ok(['legacy', 'new'].includes(mine[0].backend));
    assert.ok(mine[0].ts && mine[0].level === 'info');
  });

  it('an admin change is logged as a warning with the new rule version', async () => {
    await fetch(`${s.url}/admin/rollback`, { method: 'POST', headers: { 'content-type': 'application/json', 'x-request-id': 'ops-1' }, body: '{"scope":"customers"}' });
    const l = lines.find((x) => x.requestId === 'ops-1');
    assert.deepEqual([l.level, l.msg, l.scope], ['warn', 'rollback', 'customers']);
  });
});

describe('a short HTTP load run', () => {
  it('adds up: statuses, /metrics per route and backend, no double charge, sockets reused', async () => {
    const r = await httpLoad({ clients: 8, requests: 600, seed: 3 });
    assert.deepEqual(r.problems, []);
    assert.equal(r.onNew + r.onLegacy, 600);
    assert.ok(r.connectionsOpened <= 3 * 16, `${r.connectionsOpened} connections`);
  });
});
