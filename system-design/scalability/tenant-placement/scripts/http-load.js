/**
 * A short run over real HTTP on loopback ports: gateway, router, four servers, twelve customers. In the middle a
 * busy customer is moved while they write, and a server is killed and started again. It reports speed, which depends
 * on the machine, and checks only what is right: nothing lost, nothing doubled, no row of somebody else, and nobody
 * refused who does not live on the dead server.
 *
 * The events come after a number of requests and not after a time, so a slow machine plays the same story.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { Random } from '../src/clock.js';
import { startService } from '../src/index.js';
import { percentile } from '../src/sizer.js';
import { CLEAN, Judge } from './judge.js';
import { TEST_KEYS } from './world.js';

const BRANCHES = ['berlin', 'paris', 'rome'];
const open = Object.freeze({ rate: 1e6, burst: 1e6 }); // this run is about right answers, not about limits

/** @param {number} n a millisecond is enough: this waits for something else to happen, and nothing depends on how long */
const pause = (n = 1) => new Promise((resolve) => setTimeout(resolve, n));

/**
 * @param {{customers?: number, clients?: number, requests?: number, seed?: number}} [o] `clients` per customer, `requests` in all
 * @returns {Promise<object>} the report; `problems` lists every failed check
 */
export async function httpLoad({ customers = 12, clients = 2, requests = 6000, seed = 42 } = {}) {
  const service = await startService({ keys: TEST_KEYS, gateway: { plans: { starter: { shared: open, own: open } }, timeoutMs: 30_000 } });
  const { platform, gateway, url } = service;
  const judge = new Judge();
  const problems = [];
  const names = Array.from({ length: customers }, (_, i) => `c${i + 1}`);
  const deadServer = 's2';
  try {
    names.forEach((name, i) => platform.signUp(name, { server: `s${(i % 3) + 1}`, copy: null }));
    await gateway.router.refresh();
    const counts = { sent: 0, again: 0, byStatus: {} };
    const ms = [];
    const downFor = new Set(names.filter((_, i) => `s${(i % 3) + 1}` === deadServer));
    let killed = false;
    const refusedWithout = new Set();

    const ask = async (tenant, method, path, body, key) => {
      const at = performance.now();
      const res = await fetch(url + path, { method, headers: { authorization: `Bearer ${platform.login(tenant)}`, ...(key && { 'idempotency-key': key }) }, body: body && JSON.stringify(body) });
      const answer = { status: res.status, body: await res.json() };
      ms.push(performance.now() - at);
      counts.sent++;
      counts.byStatus[answer.status] = (counts.byStatus[answer.status] ?? 0) + 1;
      if (answer.status >= 500 && !(killed && downFor.has(tenant))) refusedWithout.add(`${tenant}: ${answer.status} ${answer.body.error}`);
      return answer;
    };
    const client = async (tenant, c) => {
      const random = new Random(seed * 100 + c);
      for (let n = 0; counts.sent < requests; n++) {
        const invoice = { branch: random.pick(BRANCHES), customer: `${tenant} ${c}/${n}`, cents: 1 + random.int(9999) };
        judge.sent(tenant, invoice);
        for (;;) {
          const a = await ask(tenant, 'POST', '/invoices', invoice, `k-${c}-${n}`);
          if (a.status < 300) break;
          if (a.status < 500) throw new Error(`${tenant} got ${a.status} ${a.body.error}`);
          counts.again++; // 502, 503, 504: the same key again, until somebody has an answer
          await pause();
        }
        judge.acknowledged(tenant, invoice.customer);
        const { status, body } = await ask(tenant, 'GET', '/reports/largest');
        if (status === 200 && body.largest.some((r) => !r.customer.startsWith(`${tenant} `))) problems.push(`${tenant} saw somebody else's invoice`);
      }
    };

    const reached = async (n) => {
      while (counts.sent < n) await pause();
    };
    const mover = names[0];
    const moves = [];
    const moveTo = async (server) => {
      const { need } = platform.store.map.units[mover];
      moves.push((await platform.carryOut({ start: [], unit: mover, targets: [{ unit: mover, server, copy: null, need, gb: 1 }], branches: null, reason: 'load test' })).outcome);
    };
    const story = async () => {
      await reached(requests * 0.2);
      await moveTo('s3');
      await reached(requests * 0.4);
      killed = true;
      await service.kill(deadServer);
      await reached(requests * 0.6);
      await service.restart(deadServer);
      await reached(requests * 0.8);
      await moveTo('s1');
    };
    const began = performance.now();
    await Promise.all([story(), ...names.flatMap((name, i) => Array.from({ length: clients }, (_, k) => client(name, i * clients + k)))]);
    const seconds = (performance.now() - began) / 1000;

    const verdict = judge.verdict(platform);
    for (const [what, n] of Object.entries(verdict)) if (n !== CLEAN[what]) problems.push(`${what}: ${n}`);
    if (moves.join() !== 'done,done') problems.push(`moves: ${moves.join()}`);
    problems.push(...refusedWithout);
    const text = await (await fetch(`${url}/metrics`)).text();
    const counted = text.split('\n').filter((l) => l.startsWith('gateway_requests_total{')).reduce((sum, l) => sum + Number(l.split(' ').at(-1)), 0);
    if (counted !== counts.sent) problems.push(`/metrics counts ${counted} requests, the clients sent ${counts.sent}`);
    return {
      customers, requests: counts.sent, acknowledged: judge.count, ...verdict, movesUnderLoad: moves.length, redirects: gateway.router.stats.redirects, sentAgain: counts.again, byStatus: counts.byStatus,
      perSecond: Math.round(counts.sent / seconds), p50Ms: Math.round(percentile(ms, 0.5) * 10) / 10, p99Ms: Math.round(percentile(ms, 0.99) * 10) / 10, problems,
    };
  } finally {
    await service.close();
  }
}
