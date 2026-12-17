/**
 * A short real HTTP load run: the service on 127.0.0.1 (port 0, so it never
 * clashes with anything), one live SSE stream per user, N concurrent
 * senders posting a few thousand messages (some of them retries with a
 * client id already used). It reports req/s and p50/p95/p99 of the POSTs
 * and of the push (POST start to the event arriving on a recipient's
 * stream), which depend on the machine, and checks only correctness: no
 * errors, every retry answered as a duplicate, every recipient stream got
 * every message exactly once and in seq order, and /metrics adds up.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { buildApp } from '../src/index.js';
import { Registry, percentile } from '../src/metrics.js';
import { createServer, stopServer } from '../src/service.js';
import { mulberry32 } from '../src/simulation.js';
import { SseParser } from '../src/sse.js';

const r2 = (x) => Math.round(x * 100) / 100;

function openStream(base, user) {
  return new Promise((resolve, reject) => {
    const req = http.get(`${base}/events`, { headers: { 'x-user-id': user, 'x-device-id': 'phone' } }, (res) => {
      const parser = new SseParser();
      const stream = { user, messages: [], close: () => req.destroy(), onMessage: null };
      res.on('data', (chunk) => {
        for (const e of parser.push(chunk)) {
          if (e.event !== 'message') continue;
          stream.messages.push({ ...e.data, receivedAt: performance.now() });
          stream.onMessage?.();
        }
      });
      res.on('error', () => {});
      resolve(stream);
    });
    req.on('error', (err) => {
      if (err.code !== 'ECONNRESET') reject(err);
    });
  });
}

/**
 * @param {{users?: number, groups?: number, groupSize?: number, clients?: number, messages?: number, retryFraction?: number, seed?: number}} [options]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ users = 24, groups = 6, groupSize = 6, clients = 16, messages = 2000, retryFraction = 0.1, seed = 17 } = {}) {
  const app = buildApp();
  const metrics = new Registry();
  const server = createServer(app, { keepAliveMs: 0, metrics });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const problems = [];
  const streams = [];
  const post = async (user, path, body) => {
    const r = await fetch(`${base}${path}`, { method: 'POST', headers: { 'x-user-id': user, 'x-device-id': 'phone', 'content-type': 'application/json' }, body: JSON.stringify(body) });
    return { status: r.status, body: await r.json() };
  };
  try {
    const names = Array.from({ length: users }, (_, i) => `user${i}`);
    for (const u of names) streams.push(await openStream(base, u));
    const rand = mulberry32(seed);

    // Conversations: groups plus a ring of direct chats.
    const convs = [];
    for (let g = 0; g < groups; g++) {
      const members = new Set();
      while (members.size < groupSize) members.add(names[Math.floor(rand() * users)]);
      const [creator, ...rest] = [...members];
      const r = await post(creator, '/conversations', { type: 'group', name: `group ${g}`, members: rest });
      if (r.status !== 201) problems.push(`create group ${g}: status ${r.status}`);
      convs.push({ id: r.body.id, members: r.body.members });
    }
    for (let i = 0; i < users; i++) {
      const r = await post(names[i], '/conversations', { type: 'direct', with: names[(i + 1) % users] });
      convs.push({ id: r.body.id, members: r.body.members });
    }

    // The plan: who sends what; some sends repeat an earlier client id (a retry).
    const plan = [];
    for (let i = 0; i < messages; i++) {
      if (plan.length > 0 && rand() < retryFraction) {
        plan.push({ ...plan[Math.floor(rand() * plan.length)], retry: true });
        continue;
      }
      const conv = convs[Math.floor(rand() * convs.length)];
      const sender = conv.members[Math.floor(rand() * conv.members.length)];
      plan.push({ conv, sender, clientMsgId: `m${i}`, retry: false });
    }

    const latencies = [];
    const sentAt = new Map();
    const stored = new Map(); // clientMsgId -> message
    let next = 0;
    let retries = 0;
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async () => {
      while (next < plan.length) {
        const p = plan[next++];
        const t = performance.now();
        if (!p.retry) sentAt.set(p.clientMsgId, t);
        const r = await post(p.sender, `/conversations/${encodeURIComponent(p.conv.id)}/messages`, { body: `hello ${p.clientMsgId}`, clientMsgId: p.clientMsgId });
        latencies.push(performance.now() - t);
        // A retry may race its original; whichever arrives first is stored.
        if (r.status === 201) {
          if (stored.has(p.clientMsgId)) problems.push(`${p.clientMsgId} stored twice`);
          stored.set(p.clientMsgId, r.body.message);
        } else if (r.status === 200 && r.body.duplicate === true) retries++;
        else problems.push(`send ${p.clientMsgId}: status ${r.status}`);
      }
    }));
    const elapsed = (performance.now() - started) / 1000;

    // Wait (bounded) until every recipient stream has every message.
    const expected = new Map(streams.map((s) => [s.user, 0]));
    for (const m of stored.values()) {
      const conv = convs.find((c) => c.id === m.conversationId);
      for (const u of conv.members) if (u !== m.sender) expected.set(u, expected.get(u) + 1);
    }
    const others = (s) => s.messages.filter((m) => m.sender !== s.user).length;
    const deadline = performance.now() + 10_000;
    while (performance.now() < deadline && streams.some((s) => others(s) < expected.get(s.user))) await new Promise((r) => setTimeout(r, 20));

    // Every message exactly once and in order, per stream and conversation.
    const pushLatencies = [];
    for (const s of streams) {
      const seen = new Set();
      const lastSeq = new Map();
      for (const m of s.messages) {
        const id = `${m.conversationId}:${m.seq}`;
        if (seen.has(id)) problems.push(`${s.user} got ${id} twice`);
        seen.add(id);
        if (m.seq <= (lastSeq.get(m.conversationId) ?? 0)) problems.push(`${s.user}: ${id} out of order`);
        lastSeq.set(m.conversationId, m.seq);
        if (m.sender !== s.user) pushLatencies.push(m.receivedAt - sentAt.get(m.clientMsgId));
      }
      if (others(s) !== expected.get(s.user)) problems.push(`${s.user} got ${others(s)} of ${expected.get(s.user)} messages`);
    }

    // /metrics must agree with what the clients saw.
    const text = await (await fetch(`${base}/metrics`)).text();
    const metric = (re) => Number(text.match(re)?.[1] ?? NaN);
    const storedMetric = metric(/^chat_messages_total\{result="stored"\} (\d+)$/m);
    const dupMetric = metric(/^chat_messages_total\{result="duplicate"\} (\d+)$/m);
    if (storedMetric !== stored.size) problems.push(`/metrics stored ${storedMetric}, clients saw ${stored.size}`);
    if (dupMetric !== retries) problems.push(`/metrics duplicates ${dupMetric}, clients saw ${retries}`);
    const posts = metric(/^http_requests_total\{route="messages",status="201"\} (\d+)$/m) + (retries > 0 ? metric(/^http_requests_total\{route="messages",status="200"\} (\d+)$/m) : 0);
    if (posts !== plan.length) problems.push(`/metrics counted ${posts} message POSTs, sent ${plan.length}`);

    return {
      clients,
      streams: streams.length,
      requests: plan.length,
      retries,
      reqPerSec: Math.round(plan.length / elapsed),
      p50Ms: r2(percentile(latencies, 50)),
      p95Ms: r2(percentile(latencies, 95)),
      p99Ms: r2(percentile(latencies, 99)),
      pushP50Ms: r2(percentile(pushLatencies, 50)),
      pushP99Ms: r2(percentile(pushLatencies, 99)),
      eventsDelivered: pushLatencies.length,
      metricsStored: storedMetric,
      problems,
    };
  } finally {
    for (const s of streams) s.close();
    await stopServer(server, app);
  }
}
