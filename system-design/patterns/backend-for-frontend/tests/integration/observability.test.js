/**
 * Integration tests for observability: GET /metrics per BFF and per
 * downstream, structured logs with the request id, and a short real load
 * run that checks correctness (not speed).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { startStack } from '../../src/index.js';
import { createLogger } from '../../src/log.js';
import { httpLoad, metricSum } from '../../scripts/http-load.js';

describe('metrics and logs over HTTP', () => {
  let stack;
  const lines = [];
  before(async () => {
    stack = await startStack({ port: 0, timeoutScale: 20, logger: createLogger({ sink: (l) => lines.push(JSON.parse(l)) }) });
  });
  after(() => stack.close());

  it('GET /metrics has screens per BFF, calls per downstream and pool gauges', async () => {
    for (const p of ['/mobile/v2/home', '/web/products/p0003', '/gateway/products/p0003']) {
      assert.equal((await fetch(stack.url + p, { headers: { 'x-user-id': 'ana' } })).status, 200);
    }
    const r = await fetch(stack.url + '/metrics');
    assert.match(r.headers.get('content-type'), /text\/plain; version=0.0.4/);
    const text = await r.text();
    for (const bff of ['mobile', 'web', 'gateway']) {
      assert.ok(metricSum(text, 'bff_screens_total', { bff }) >= 1, bff);
    }
    for (const d of ['catalog', 'pricing', 'reviews', 'recommendations']) {
      assert.match(text, new RegExp(`bff_downstream_calls_total\\{bff="web",downstream="${d}"`));
      assert.match(text, new RegExp(`bff_pool_sockets\\{downstream="${d}",state="idle"\\}`));
    }
    assert.match(text, /bff_screen_duration_seconds_bucket\{bff="mobile",screen="mobile_v2_home",le="\+Inf"\} 1/);
    assert.match(text, /http_requests_total\{route="web_product",status="200"\} 1/);
    assert.doesNotMatch(text, /p0003/, 'no product ids in labels');
  });

  it('each downstream serves its own /metrics', async () => {
    const text = await (await fetch(stack.url + '/svc/catalog/metrics')).text();
    assert.match(text, /downstream_requests_total\{op="getMany",service="catalog",status="200"\} [1-9]/);
    assert.match(text, /downstream_batch_keys_count\{op="getMany",service="catalog"\}/);
  });

  it('an unknown service under /svc is 404, also when its name is a property of every object', async () => {
    for (const name of ['nope', 'constructor', '__proto__']) {
      assert.equal((await fetch(`${stack.url}/svc/${name}/x`)).status, 404, name);
    }
    assert.equal(lines.filter((l) => l.level === 'error').length, 0);
  });

  it('an unexpected error answers 500 without details, the log has the stack and the request id', async () => {
    const { handle } = stack.downstreams.pricing;
    stack.downstreams.pricing.handle = async () => {
      throw new TypeError('secret detail');
    };
    try {
      const r = await fetch(`${stack.url}/svc/pricing/prices`, { headers: { 'x-request-id': 'log-test-500' } });
      assert.equal(r.status, 500);
      assert.deepEqual(await r.json(), { error: 'internal error' });
    } finally {
      stack.downstreams.pricing.handle = handle;
    }
    const line = lines.find((l) => l.requestId === 'log-test-500');
    assert.equal(line.level, 'error');
    assert.match(line.error, /secret detail/);
  });

  it('writes one JSON log line per request with the request id', async () => {
    await fetch(stack.url + '/web/products/p0009', { headers: { 'x-request-id': 'log-test-1', 'x-user-id': 'ana' } });
    const line = lines.find((l) => l.requestId === 'log-test-1');
    assert.equal(line.msg, 'request');
    assert.equal(line.route, 'web_product');
    assert.equal(line.status, 200);
  });
});

describe('short real load run', () => {
  it('600 requests from 8 clients: all correct, metrics add up, connections reused', async () => {
    const r = await httpLoad({ clients: 8, requests: 600, seed: 3 });
    assert.deepEqual(r.problems, []);
    assert.equal(r.requests, 600);
    assert.ok(r.connectionsOpened <= 128);
  });
});
