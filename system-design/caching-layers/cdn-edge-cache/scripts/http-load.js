/**
 * A short real HTTP load run: the whole stack (edge PoP with 2 servers,
 * shield, origin) on 127.0.0.1 port 0, N concurrent clients making a few
 * thousand requests: articles in both encodings (some with tracking
 * parameters), images, the app bundle, the live manifest, a personal
 * /api/me answer, the A/B landing page, signed private links, geo
 * redirects and conditional requests. Halfway through, the newsroom edits
 * an article and purges its tag.
 *
 * It reports req/s and p50/p95/p99 (machine-dependent) and checks only
 * correctness: no errors, every status and body as expected, nobody
 * ever gets another user's /api/me, every user stays in their A/B bucket,
 * each article arrives in the encoding asked for, and /metrics adds up
 * between tiers (edge requests = client requests; shield requests = edge
 * upstream requests; origin requests = shield upstream requests).
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from '../src/clock.js';
import { abBucket } from '../src/edge-compute.js';
import { startStack } from '../src/index.js';
import { percentile } from '../src/metrics.js';
import { zipf } from '../src/simulation.js';

const r2 = (x) => Math.round(x * 100) / 100;

/** Sums every sample of a metric whose labels match `filter`. */
export function metricSum(text, name, filter = {}) {
  let total = 0;
  for (const line of text.split('\n')) {
    if (!line.startsWith(`${name}{`) && !line.startsWith(`${name} `)) continue;
    const labels = Object.fromEntries([...line.matchAll(/(\w+)="([^"]*)"/g)].map((m) => [m[1], m[2]]));
    if (Object.entries(filter).every(([k, v]) => labels[k] === v)) total += Number(line.slice(line.lastIndexOf(' ') + 1));
  }
  return total;
}

/**
 * @param {{clients?: number, requests?: number, seed?: number}} [o]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, requests = 3000, seed = 11 } = {}) {
  const stack = await startStack({ port: 0 });
  const problems = [];
  try {
    const rand = mulberry32(seed);
    const article = zipf(200, 1.0);
    const image = zipf(300, 0.9);
    const plan = [];
    for (let i = 0; i < requests; i++) {
      const u = rand();
      const user = `u${Math.floor(rand() * 100)}`;
      if (u < 0.35) {
        const id = article(rand());
        const gzip = rand() < 0.8;
        const q = rand() < 0.15 ? '?utm_source=push' : '';
        // fetch() decompresses gzip itself; the header says what travelled on the wire.
        plan.push({ path: `/articles/${id}${q}`, headers: { 'accept-encoding': gzip ? 'gzip' : 'identity' }, expect: 200, check: (res, body) => (
          body.toString('utf8').startsWith(`/articles/${id} v`) && (res.headers.get('content-encoding') === 'gzip') === gzip
        ) });
      } else if (u < 0.6) plan.push({ path: `/images/${image(rand())}.jpg`, expect: 200, check: (res) => res.headers.get('content-type') === 'image/jpeg' });
      else if (u < 0.65) plan.push({ path: '/static/app.r1a2b3.js', expect: 200, check: (res) => res.headers.get('cache-control').includes('immutable') });
      else if (u < 0.72) plan.push({ path: '/live/manifest.m3u8', expect: 200, check: (_res, body) => body.toString().startsWith('#EXTM3U') });
      else if (u < 0.8) plan.push({ path: '/api/me', headers: { 'x-user': user }, expect: 200, check: (_res, body) => JSON.parse(body).user === user, me: true });
      else if (u < 0.88) plan.push({ path: '/landing', headers: { cookie: `uid=${user}` }, expect: 200, check: (res) => res.headers.get('x-variant') === (abBucket(user) < 50 ? 'B' : 'A') });
      else if (u < 0.93) plan.push({ signed: `/private/report-${1 + Math.floor(rand() * 5)}.pdf`, expect: 200, check: (res) => res.headers.get('content-type') === 'application/pdf' });
      else if (u < 0.96) plan.push({ path: '/', headers: { 'x-client-country': rand() < 0.5 ? 'FR' : 'US' }, expect: 302, check: (res) => /^\/(fr|en)\/$/.test(res.headers.get('location')) });
      else plan.push({ path: '/images/1.jpg', conditional: true, expect: 304, check: () => true });
    }
    // The ETag a browser would hold for /images/1.jpg.
    const etag = (await fetch(`${stack.url}/images/1.jpg`)).headers.get('etag');
    let contentRequests = 1;

    const latencies = [];
    let meChecked = 0;
    let next = 0;
    let purged = false;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async () => {
      while (next < plan.length) {
        const i = next++;
        const p = plan[i];
        if (!purged && i >= plan.length / 2) {
          purged = true;
          stack.origin.bump('/articles/1');
          await stack.purge({ tag: 'article-1' });
        }
        const path = p.signed ? stack.sign(p.signed, 300) : p.path;
        const headers = { ...(p.headers ?? {}), ...(p.conditional ? { 'if-none-match': etag } : {}) };
        const t = performance.now();
        const res = await fetch(stack.url + path, { headers, redirect: 'manual' });
        const body = Buffer.from(await res.arrayBuffer());
        latencies.push(performance.now() - t);
        contentRequests++;
        if (res.status !== p.expect) {
          problems.push(`${path}: status ${res.status}, expected ${p.expect}`);
          continue;
        }
        if (!p.check(res, body)) problems.push(`${path}: unexpected answer`);
        if (p.me) meChecked++;
      }
    }));
    const elapsed = (performance.now() - started) / 1000;

    // /metrics must add up from tier to tier.
    const text = await (await fetch(`${stack.url}/metrics`)).text();
    const edgeRequests = metricSum(text, 'cdn_requests_total', { tier: 'edge' });
    if (edgeRequests !== contentRequests) problems.push(`/metrics: edge answered ${edgeRequests}, clients sent ${contentRequests}`);
    const edgeUp = metricSum(text, 'cdn_upstream_requests_total', { tier: 'edge', outcome: 'sent' });
    const shieldRequests = metricSum(text, 'cdn_requests_total', { tier: 'shield' });
    if (edgeUp !== shieldRequests) problems.push(`/metrics: edge sent ${edgeUp} upstream, shield answered ${shieldRequests}`);
    const shieldUp = metricSum(text, 'cdn_upstream_requests_total', { tier: 'shield', outcome: 'sent' });
    const originRequests = metricSum(text, 'origin_requests_total');
    if (shieldUp !== originRequests) problems.push(`/metrics: shield sent ${shieldUp} upstream, origin answered ${originRequests}`);
    const errors = metricSum(text, 'cdn_requests_total', { result: 'error' });
    if (errors > 0) problems.push(`/metrics: ${errors} error answers`);
    const hits = ['hit', 'stale', 'collapsed'].reduce((t, r) => t + metricSum(text, 'cdn_requests_total', { tier: 'edge', result: r }), 0);

    return {
      clients,
      requests: plan.length,
      reqPerSec: Math.round(plan.length / elapsed),
      p50Ms: r2(percentile(latencies, 50)),
      p95Ms: r2(percentile(latencies, 95)),
      p99Ms: r2(percentile(latencies, 99)),
      edgeHitPct: Math.round((1000 * hits) / edgeRequests) / 10,
      shieldRequests,
      originRequests,
      personalAnswersChecked: meChecked,
      problems,
    };
  } finally {
    await stack.close();
  }
}
