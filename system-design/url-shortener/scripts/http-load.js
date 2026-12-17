/**
 * A short real HTTP load run: the scaled service on 127.0.0.1 (port 0, so
 * it never clashes with anything), N concurrent clients, a few thousand
 * requests. It reports req/s and p50/p95/p99, which depend on the machine,
 * and checks only correctness: no errors, every redirect lands on the
 * right URL, and the counts add up in /metrics and in the click analytics.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { buildScaledApp } from '../src/index.js';
import { percentile } from '../src/metrics.js';
import { createServer } from '../src/service.js';
import { mulberry32, zipfSampler } from '../src/simulation.js';

/**
 * @param {{clients?: number, links?: number, redirects?: number, seed?: number}} [options]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 32, links = 200, redirects = 3000, seed = 7 } = {}) {
  // Rate limits off: every client shares 127.0.0.1, which would look like one abusive IP.
  const parts = buildScaledApp({ limits: false, baseUrl: 'http://sho.rt' });
  const server = createServer(parts.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const problems = [];
  try {
    // 1. Create the links (concurrently).
    const created = new Array(links);
    let next = 0;
    await Promise.all(
      Array.from({ length: Math.min(clients, links) }, async () => {
        while (next < links) {
          const i = next++;
          const r = await fetch(`${base}/shorten`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ url: `https://example.com/page/${i}` }) });
          if (r.status !== 201) problems.push(`create ${i}: status ${r.status}`);
          created[i] = (await r.json()).code;
        }
      }),
    );

    // 2. Zipf-distributed redirects from N concurrent clients.
    const rand = mulberry32(seed);
    const zipf = zipfSampler(links, 1.0, rand);
    const plan = Array.from({ length: redirects }, () => zipf());
    const expected = new Map();
    for (const i of plan) expected.set(created[i], (expected.get(created[i]) ?? 0) + 1);
    const latencies = [];
    let cursor = 0;
    const started = performance.now();
    await Promise.all(
      Array.from({ length: clients }, async () => {
        while (cursor < plan.length) {
          const i = plan[cursor++];
          const t = performance.now();
          const r = await fetch(`${base}/${created[i]}`, { redirect: 'manual' });
          latencies.push(performance.now() - t);
          if (r.status !== 302) problems.push(`redirect ${created[i]}: status ${r.status}`);
          else if (r.headers.get('location') !== `https://example.com/page/${i}`) problems.push(`redirect ${created[i]}: wrong location`);
        }
      }),
    );
    const seconds = (performance.now() - started) / 1000;

    // 3. Counts add up: server metrics and (after the pipeline drains) analytics.
    const metrics = await (await fetch(`${base}/metrics`)).text();
    const served = Number(metrics.match(/^http_requests_total\{route="redirect",status="302"\} (\d+)$/m)?.[1] ?? 0);
    if (served !== redirects) problems.push(`metrics count ${served} redirects, sent ${redirects}`);
    parts.pump();
    let clicks = 0;
    for (const [code, n] of expected) {
      const total = parts.analytics.summary(code).total;
      clicks += total;
      if (total !== n) problems.push(`analytics for ${code}: ${total}, expected ${n}`);
    }
    return {
      clients,
      links,
      redirects,
      seconds: Math.round(seconds * 1000) / 1000,
      reqPerSec: Math.round(redirects / seconds),
      p50Ms: Math.round(percentile(latencies, 50) * 100) / 100,
      p95Ms: Math.round(percentile(latencies, 95) * 100) / 100,
      p99Ms: Math.round(percentile(latencies, 99) * 100) / 100,
      metricsRedirects: served,
      analyticsClicks: clicks,
      cacheHitRatioPct: Math.round(parts.store.stats().hitRatio * 1000) / 10,
      problems,
    };
  } finally {
    parts.stop();
    await new Promise((resolve) => server.close(resolve));
  }
}
