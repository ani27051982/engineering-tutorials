/**
 * Unit tests of edge compute (geo redirect, sticky A/B bucket, signed
 * URLs), the metrics and logs, the capacity plan and a small run of the
 * simulation (same seed, same numbers).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { capacityPlan, planAt } from '../../src/capacity.js';
import { buildCdn } from '../../src/cdn.js';
import { VirtualScheduler } from '../../src/clock.js';
import { abBucket, createEdgeFunctions, localeFor, signUrl, verifySignedUrl } from '../../src/edge-compute.js';
import { createLogger, requestIdFrom } from '../../src/log.js';
import { percentile, Registry } from '../../src/metrics.js';
import { registerCdnMetrics } from '../../src/observability.js';
import { Origin } from '../../src/origin.js';
import { runConfig, WORKLOAD, zipf } from '../../src/simulation.js';
import { edgeWorld, get } from '../helpers.js';

const SECRET = 'k';
const clockAt = (ms) => ({ now: () => ms });

describe('edge compute', () => {
  it('geo redirect: / goes to the locale of the client country, privately cached', () => {
    const fx = createEdgeFunctions({ clock: clockAt(0) });
    const r = fx.onRequest(get('/', { 'x-client-country': 'AT' }));
    assert.equal(r.status, 302);
    assert.equal(r.headers.location, '/de/');
    assert.match(r.headers['cache-control'], /private/);
    assert.equal(localeFor('JP'), 'en');
    assert.equal(fx.onRequest(get('/de/')), undefined, 'other paths go on to the cache');
  });

  it('A/B: the bucket is sticky per user, about 50/50, and a client cannot choose it', () => {
    const fx = createEdgeFunctions({ clock: clockAt(0) });
    const users = Array.from({ length: 2_000 }, (_, i) => `u${i}`);
    const b = users.filter((u) => abBucket(u) < 50).length / users.length;
    assert.ok(b > 0.45 && b < 0.55, `share in B: ${b}`);
    for (const u of users.slice(0, 50)) assert.equal(abBucket(u), abBucket(u));
    const req = get('/landing', { cookie: 'theme=dark; uid=u7', 'x-variant': 'B' });
    fx.onRequest(req);
    assert.equal(req.headers['x-variant'], abBucket('u7') < 50 ? 'B' : 'A');
    const plain = get('/articles/1', { 'x-variant': 'B' });
    fx.onRequest(plain);
    assert.equal(plain.headers['x-variant'], undefined, 'a client-sent variant header is dropped');
  });

  it('signed URLs: valid until expiry; expired, tampered or missing are refused', () => {
    const url = signUrl('/private/r.pdf', 1_000, SECRET);
    assert.deepEqual(verifySignedUrl(url, 999, SECRET), { ok: true, reason: 'ok' });
    assert.equal(verifySignedUrl(url, 1_000, SECRET).reason, 'expired');
    assert.equal(verifySignedUrl(url.replace('r.pdf', 's.pdf'), 10, SECRET).reason, 'bad-signature');
    assert.equal(verifySignedUrl(url.replace('expires=1000', 'expires=9999'), 10, SECRET).reason, 'bad-signature');
    assert.equal(verifySignedUrl(url, 10, 'other').reason, 'bad-signature');
    assert.equal(verifySignedUrl('/private/r.pdf', 10, SECRET).reason, 'missing');
    const fx = createEdgeFunctions({ secret: SECRET, clock: clockAt(2_000_000) });
    assert.equal(fx.onRequest(get(url)).status, 403);
    assert.equal(fx.counts.signedRejected.expired, 1);
  });

  it('through the edge: one cached copy serves every valid signature, an expired link is refused even when cached', async () => {
    let nowMs = 0;
    const fx = createEdgeFunctions({ secret: SECRET, clock: { now: () => nowMs } });
    const w = edgeWorld({ functions: fx });
    const a = await w.at(0, get(signUrl('/private/r.pdf', 100, SECRET)));
    const b = await w.at(10, get(signUrl('/private/r.pdf', 200, SECRET)));
    assert.equal(a.status, 200);
    assert.equal(b.cache, 'hit', 'the signature params are not part of the cache key');
    nowMs = 150_000;
    assert.equal((await w.at(20, get(signUrl('/private/r.pdf', 100, SECRET)))).status, 403);
  });
});

describe('observability', () => {
  it('GET /metrics text has per-tier hit, miss and stale counters and the latency summary', async () => {
    const timers = new VirtualScheduler();
    const origin = new Origin({ timers, materialise: false });
    const cdn = buildCdn({ timers, origin, serversPerPop: 2, regions: [{ name: 'eu', country: 'DE', shieldToOriginMs: 85, pops: [{ id: 'fra', clientMs: 8, shieldMs: 6 }] }] });
    const registry = new Registry();
    const m = registerCdnMetrics(registry, { nodes: cdn.nodes, origin, pops: () => cdn.pops });
    for (const t of [0, 100, 12_000]) {
      await timers.run(t);
      const r = await timers.settle(() => cdn.request('fra', get('/articles/1')));
      m.latency.observe({ tier: 'edge', cache: r.cache }, 0.01);
    }
    const text = registry.render();
    assert.match(text, /cdn_requests_total\{node="fra-\d",result="hit",tier="edge"\} 1/);
    assert.match(text, /cdn_requests_total\{node="fra-\d",result="miss",tier="edge"\} 1/);
    assert.match(text, /cdn_requests_total\{node="shield-eu",result="miss",tier="shield"\} 1/);
    assert.match(text, /cdn_stale_served_total\{node="fra-\d",reason="while_revalidate",tier="edge"\} 1/);
    assert.match(text, /origin_requests_total\{result="ok"\} 1/);
    assert.match(text, /origin_requests_total\{result="not_modified"\} 1/, 'the background refresh was a 304');
    assert.match(text, /origin_up 1/);
    assert.match(text, /cdn_request_duration_seconds_count\{cache="hit",tier="edge"\} 1/);
    const q = m.latency.summary({ cache: 'hit', tier: 'edge' });
    assert.deepEqual(q, { count: 1, p50: 0.01, p95: 0.01, p99: 0.01 }, 'the histogram gives p50, p95 and p99');
    assert.doesNotMatch(text, /articles\/1/, 'no URL in a label');
  });

  it('percentile is nearest-rank', () => {
    const v = Array.from({ length: 100 }, (_, i) => i + 1);
    assert.equal(percentile(v, 50), 50);
    assert.equal(percentile(v, 99), 99);
  });

  it('log lines are JSON with the request id; a bad incoming id is replaced', () => {
    const lines = [];
    const log = createLogger({ sink: (l) => lines.push(l), clock: clockAt(0), base: { service: 'edge' } }).child({ requestId: requestIdFrom('abc-123') });
    log.info('request', { path: '/articles/1', cache: 'hit' });
    const line = JSON.parse(lines[0]);
    assert.equal(line.requestId, 'abc-123');
    assert.equal(line.service, 'edge');
    assert.equal(line.cache, 'hit');
    assert.equal(requestIdFrom('bad id\n', () => 'new'), 'new');
  });
});

describe('capacity and simulation', () => {
  it('the capacity plan scales linearly in traffic, with more PoPs and servers', () => {
    const [x1, x10, x100] = capacityPlan().at;
    assert.equal(x1.peakReqPerSec, 260_417);
    assert.equal(x10.peakReqPerSec, 2_604_167);
    assert.ok(x100.edgeServers > x10.edgeServers && x10.edgeServers > x1.edgeServers);
    assert.ok(x1.originReqPerSec.cold > 4 * x1.originReqPerSec.warm, 'a cold cache sends several times more to the origin');
    assert.equal(planAt(1).serversPerPop, 4);
  });

  it('zipf sampler favours rank 1 and stays in range', () => {
    const sample = zipf(100, 1.0);
    let r = 0;
    const counts = new Array(101).fill(0);
    for (let i = 0; i < 10_000; i++) counts[sample(((r = (r * 9301 + 49297) % 233280) / 233280))]++;
    assert.equal(counts[0], 0);
    assert.ok(counts[1] > counts[2] && counts[2] > counts[10]);
  });

  it('a short simulation is deterministic and the shield cuts origin requests', async () => {
    const small = { ...WORKLOAD, durationSec: 3, ratePerSec: 300 };
    const a = await runConfig({ name: 'no shield', shield: 'none', collapsing: false }, small);
    const b = await runConfig({ name: 'no shield', shield: 'none', collapsing: false }, small);
    const c = await runConfig({ name: 'shield + collapsing', shield: 'regional', collapsing: true }, small);
    assert.deepEqual(a, b);
    assert.equal(a.requests, c.requests);
    assert.ok(c.originRequests < a.originRequests, `${c.originRequests} vs ${a.originRequests}`);
    assert.ok(a.p50Ms <= a.p95Ms && a.p95Ms <= a.p99Ms);
  });
});
