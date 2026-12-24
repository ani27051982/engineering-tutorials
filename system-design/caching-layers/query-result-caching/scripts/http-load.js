/**
 * A short real HTTP run: the whole service on 127.0.0.1 port 0, N clients
 * that read listing pages and write products at the same time.
 *
 * It reports req/s and latency (they depend on the machine) and checks only
 * correctness. Every answer names the snapshot it belongs to (X-Lsn), and
 * every write returns its LSN. So after the run the writes are replayed, one
 * LSN at a time, on a separate table, and each answer must equal a slow scan
 * of that table at the answer's own LSN. A fresh hit must also equal it at
 * the last LSN the cache had applied. Stale answers must be inside the
 * bound, and a client that sends X-Min-Lsn must see its own write.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from '../src/clock.js';
import { startServer } from '../src/index.js';
import { answerText, slowRun } from '../src/oracle.js';
import { percentile } from '../src/simulation.js';
import { CATEGORIES, queryMix, randomProduct, shopTable } from '../src/workload.js';

const r2 = (x) => Math.round(x * 100) / 100;

/** The URL that asks for a normalised query. */
export function urlOf(q) {
  const p = new URLSearchParams();
  if (q.category !== null) p.set('category', q.category);
  p.set('minPrice', q.minPrice);
  p.set('maxPrice', q.maxPrice);
  if (q.inStock) p.set('inStock', '1');
  if (q.kind === 'count') return `/products/count?${p}`;
  p.set('sort', `${q.dir === -1 ? '-' : ''}${q.sort}`);
  p.set('limit', q.limit);
  p.set('offset', q.offset);
  return `/products?${p}`;
}

/** Sums the samples of one metric whose line contains `label`. */
export function metricSum(text, name, label = '') {
  return text.split('\n').filter((l) => (l.startsWith(`${name} `) || l.startsWith(`${name}{`)) && l.includes(label)).reduce((n, l) => n + Number(l.slice(l.lastIndexOf(' ') + 1)), 0);
}

/**
 * Replays the writes in LSN order and checks each answer against the table
 * as it was then.
 * @param {object[]} writes {lsn, id, product} where product is null for a delete
 * @param {object[]} answers {query, lsn, text}
 * @param {object} shop options of the shop the server started with
 * @returns {string[]} one line per wrong answer
 */
export function replayAndCheck(writes, answers, shop) {
  const rows = new Map(shopTable(shop).rows);
  const problems = [];
  let lsn = rows.size; // the seed is one commit per product
  const pending = [...writes].sort((a, b) => a.lsn - b.lsn);
  for (const a of [...answers].sort((x, y) => x.lsn - y.lsn)) {
    for (; lsn < a.lsn; lsn++) {
      const { id, product } = pending.shift();
      if (product) rows.set(id, product);
      else rows.delete(id);
    }
    if (answerText(slowRun(rows.values(), a.query)) !== a.text) problems.push(`${a.query.key} is wrong at LSN ${a.lsn}`);
  }
  return problems;
}

/**
 * @param {{clients?: number, requests?: number, writeShare?: number, seed?: number, strategy?: string}} [o]
 * @returns {Promise<object>} the report; `problems` lists every failed check
 */
export async function httpLoad({ clients = 16, requests = 3000, writeShare = 0.05, seed = 11, strategy = 'ranges' } = {}) {
  const shop = { categories: 20, perCategory: 50 };
  const maxStaleMs = 250;
  const service = await startServer({ strategy, shop, cache: { maxStaleMs } });
  try {
    const next = queryMix(shop);
    const problems = [];
    const writes = [];
    const answers = [];
    const latency = [];
    const sources = {};
    let ownWriteReads = 0;

    const read = async (query, minLsn = 0) => {
      const t = performance.now();
      const res = await fetch(service.url + urlOf(query), { headers: minLsn > 0 ? { 'x-min-lsn': String(minLsn) } : {} });
      const body = await res.json();
      latency.push(performance.now() - t);
      const text = answerText({ rows: body.products ?? null, count: body.count ?? null });
      const [source, lsn, applied, staleMs] = ['x-cache', 'x-lsn', 'x-applied-lsn', 'x-stale-ms'].map((h) => res.headers.get(h));
      sources[source] = (sources[source] ?? 0) + 1;
      answers.push({ query, lsn: Number(lsn), text });
      if (source === 'hit') answers.push({ query, lsn: Math.max(Number(lsn), Number(applied)), text });
      if (source === 'stale' && Number(staleMs) > maxStaleMs + 1) problems.push(`${query.key} was stale for ${staleMs} ms`);
      const sees = source === 'hit' ? Math.max(Number(lsn), Number(applied)) : Number(lsn);
      if (sees < minLsn) problems.push(`${query.key} did not include the client's own write ${minLsn}`);
    };
    const write = async (rand) => {
      const u = rand();
      const id = 1 + Math.floor(rand() * 1000);
      const [method, path, body] = u < 0.2
        ? ['POST', '/products', randomProduct(rand, CATEGORIES[Math.floor(rand() * 5)])]
        : u < 0.35 ? ['DELETE', `/products/${id}`] : ['PATCH', `/products/${id}`, u < 0.7 ? { price: 500 + Math.floor(rand() * 9000) } : { stock: Math.floor(rand() * 3) }];
      const res = await fetch(service.url + path, { method, body: body && JSON.stringify(body) });
      const out = await res.json();
      if (res.status === 404) return 0; // another client deleted it first
      writes.push({ lsn: out.lsn, id: out.product?.id ?? id, product: out.product });
      return out.lsn;
    };

    const started = performance.now();
    let sent = 0;
    await Promise.all(Array.from({ length: clients }, async (_, c) => {
      const rand = mulberry32(seed * 1000 + c);
      while (sent++ < requests) {
        if (rand() < writeShare) {
          const lsn = await write(rand);
          await read(next(rand), lsn);
          ownWriteReads++;
        } else await read(next(rand));
      }
    }));
    const seconds = (performance.now() - started) / 1000;

    // Let the feed drain, then ask the server's own oracle.
    while (service.cache.applied < service.table.lsn) await new Promise((resolve) => setTimeout(resolve, 5));
    const oracle = await (await fetch(`${service.url}/_cache/verify`, { headers: { 'x-admin-token': 'dev-admin-token' } })).json();
    for (const key of oracle.wrong) problems.push(`${key} is wrong in the cache after the run`);
    problems.push(...replayAndCheck(writes, answers, shop));
    const text = await (await fetch(`${service.url}/metrics`)).text();
    const counted = metricSum(text, 'query_cache_reads_total');
    if (counted !== latency.length) problems.push(`/metrics counts ${counted} reads, clients made ${latency.length}`);
    return {
      strategy, clients, reads: latency.length, writes: writes.length, reqPerSec: Math.round((latency.length + writes.length) / seconds),
      p50Ms: r2(percentile(latency, 50)), p95Ms: r2(percentile(latency, 95)), p99Ms: r2(percentile(latency, 99)),
      hitPct: Math.round((1000 * (sources.hit ?? 0)) / latency.length) / 10, staleAnswers: sources.stale ?? 0, dbQueries: metricSum(text, 'db_queries_total'),
      answersChecked: answers.length, ownWriteReads, problems,
    };
  } finally {
    await service.close();
  }
}
