/**
 * A short real HTTP load run: the whole stack (both BFFs, the gateway and
 * the four fake services mounted under /svc/) on 127.0.0.1 port 0, N
 * concurrent clients making a few thousand requests: mobile and web
 * screens, gateway screens, and review POSTs of which some are retries
 * with an Idempotency-Key already used. It reports req/s and p50/p95/p99,
 * which depend on the machine, and checks only correctness: no errors,
 * every response has the shape its client expects, every retried POST is
 * answered as a duplicate, /metrics adds up (screens per BFF, calls seen by
 * the BFFs equal requests seen by the services), and the keep-alive pools
 * reused their sockets.
 *
 * Deadlines are multiplied by 30 here (timeoutScale) so a busy CI machine
 * does not turn into 504s: this run is about correctness, not speed.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from '../src/clock.js';
import { startStack } from '../src/index.js';
import { percentile } from '../src/metrics.js';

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
  const stack = await startStack({ port: 0, timeoutScale: 30 });
  const problems = [];
  try {
    const rand = mulberry32(seed);
    const plan = [];
    const posted = [];
    for (let i = 0; i < requests; i++) {
      const u = rand();
      const id = `p${String(1 + Math.floor(rand() * rand() * 300)).padStart(4, '0')}`;
      const user = `u${Math.floor(rand() * 200)}`;
      if (u < 0.3) plan.push({ bff: 'mobile', path: '/mobile/v2/products/' + id, user, check: (b) => b.id === id && typeof b.price === 'string' && Array.isArray(b.similar) });
      else if (u < 0.5) plan.push({ bff: 'mobile', path: `/mobile/v2/home${rand() < 0.3 ? '?cursor=eyJvIjoxMH0' : ''}`, user, check: (b) => b.items.length === 10 && Array.isArray(b.forYou) });
      else if (u < 0.55) plan.push({ bff: 'mobile', path: '/mobile/v1/home?page=2', user, check: (b) => b.products.length === 20 && b.page === 2 });
      else if (u < 0.75) plan.push({ bff: 'web', path: '/web/products/' + id, user, check: (b) => b.product.id === id && b.product.images.length === 5 });
      else if (u < 0.85) plan.push({ bff: 'web', path: '/web/products?page=' + (1 + Math.floor(rand() * 5)), user, check: (b) => b.items.length === 24 && b.totalItems === 2000 });
      else if (u < 0.95) plan.push({ bff: 'gateway', path: '/gateway/products/' + id, user, check: (b) => b.id === id && typeof b.sku === 'string' });
      else {
        const retry = posted.length > 0 && rand() < 0.3;
        const p = retry ? posted[Math.floor(rand() * posted.length)] : { id, user, key: `k${i}` };
        if (!retry) posted.push(p);
        plan.push({ bff: 'web', post: true, retry, path: `/web/products/${p.id}/reviews`, user: p.user, key: p.key, check: (b) => typeof b.consistencyToken === 'string' });
      }
    }

    const latencies = [];
    const perBff = { mobile: 0, web: 0, gateway: 0 };
    let duplicates = 0;
    let retries = 0;
    let partial = 0;
    let next = 0;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async () => {
      while (next < plan.length) {
        const p = plan[next++];
        const t = performance.now();
        const res = await fetch(stack.url + p.path, p.post
          ? { method: 'POST', headers: { 'x-user-id': p.user, 'content-type': 'application/json', 'idempotency-key': p.key }, body: JSON.stringify({ stars: 4, text: 'solid' }) }
          : { headers: { 'x-user-id': p.user } });
        const text = await res.text();
        latencies.push(performance.now() - t);
        perBff[p.bff]++;
        if (res.status !== 200) {
          problems.push(`${p.path}: status ${res.status} ${text.slice(0, 80)}`);
          continue;
        }
        if (res.headers.get('x-partial')) partial++;
        const body = JSON.parse(text);
        if (!p.check(body)) problems.push(`${p.path}: unexpected shape`);
        if (p.post) {
          if (p.retry) retries++;
          if (body.duplicate) duplicates++;
        }
      }
    }));
    const elapsed = (performance.now() - started) / 1000;

    // /metrics must agree with what the clients saw.
    const text = await (await fetch(`${stack.url}/metrics`)).text();
    for (const [bff, n] of Object.entries(perBff)) {
      const seen = metricSum(text, 'bff_screens_total', { bff });
      if (seen !== n) problems.push(`/metrics counted ${seen} ${bff} screens, clients made ${n}`);
    }
    // Every call the BFFs made (and did not refuse) reached a service.
    let served = 0;
    for (const s of ['catalog', 'pricing', 'reviews', 'recommendations']) {
      served += metricSum(await (await fetch(`${stack.url}/svc/${s}/metrics`)).text(), 'downstream_requests_total');
    }
    const calls = metricSum(text, 'bff_downstream_calls_total');
    if (calls !== served) problems.push(`BFFs made ${calls} downstream calls, services served ${served}`);
    if (duplicates !== retries) problems.push(`${retries} retried POSTs, ${duplicates} answered as duplicates`);
    const opened = metricSum(text, 'bff_pool_connections_opened_total');
    if (opened > 4 * 32) problems.push(`keep-alive: ${opened} connections opened for ${calls} calls`);

    return {
      clients,
      requests: plan.length,
      reqPerSec: Math.round(plan.length / elapsed),
      p50Ms: r2(percentile(latencies, 50)),
      p95Ms: r2(percentile(latencies, 95)),
      p99Ms: r2(percentile(latencies, 99)),
      downstreamCalls: calls,
      connectionsOpened: opened,
      partial,
      retriedPosts: retries,
      problems,
    };
  } finally {
    await stack.close();
  }
}
