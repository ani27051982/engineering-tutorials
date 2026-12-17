/**
 * A short real HTTP load run: the service on 127.0.0.1 (port 0, so it never
 * clashes with anything), resumable uploads with a dropped connection and a
 * retried chunk, then N concurrent viewer clients fetching segments (whole
 * and by byte range) and sending view reports. It reports req/s and
 * p50/p95/p99, which depend on the machine, and checks only correctness:
 * every status, every byte count, and that views and requests add up in
 * the view counter and in /metrics.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from '../src/errors.js';
import { buildApp } from '../src/index.js';
import { percentile } from '../src/metrics.js';
import { segmentBytes } from '../src/segmenter.js';
import { createServer } from '../src/service.js';
import { zipfSampler } from '../src/simulation.js';

const CHUNK = 256 * 1024;

/**
 * @param {{clients?: number, videos?: number, requests?: number, users?: number, seed?: number}} [options]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 32, videos = 8, requests = 3000, users = 300, seed = 7 } = {}) {
  const app = buildApp({ edgeCapacityBytes: 32 * 2 ** 20 });
  const server = createServer(app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const problems = [];
  const expect = (cond, msg) => {
    if (!cond) problems.push(msg);
  };
  try {
    // 1. Resumable uploads, four at a time.
    const ids = new Array(videos);
    let nextUpload = 0;
    const patch = (loc, offset, body) => fetch(`${base}${loc}`, { method: 'PATCH', headers: { 'content-type': 'application/offset+octet-stream', 'upload-offset': String(offset) }, body });
    await Promise.all(Array.from({ length: 4 }, async () => {
      while (nextUpload < videos) {
        const v = nextUpload++;
        const size = 3 * CHUNK + 1000 + v;
        const file = Buffer.alloc(size, v + 1);
        const r = await fetch(`${base}/uploads`, {
          method: 'POST', headers: { 'content-type': 'application/json' },
          body: JSON.stringify({ sizeBytes: size, title: `Load ${v}`, width: 1280, height: 720, durationMs: 20_000, channel: `ch-${v % 3}`, category: 'demo' }),
        });
        expect(r.status === 201, `create upload ${v}: ${r.status}`);
        const loc = r.headers.get('location');
        let offset = 0;
        let sent = 0;
        while (offset < size) {
          const end = Math.min(size, offset + CHUNK);
          const res = await patch(loc, offset, file.subarray(offset, end));
          sent++;
          if (sent === 2) {
            // The response "is lost": ask the server where we are, then send the same chunk again.
            const head = await fetch(`${base}${loc}`, { method: 'HEAD' });
            expect(Number(head.headers.get('upload-offset')) === end, `upload ${v}: HEAD offset ${head.headers.get('upload-offset')}, expected ${end}`);
            const again = await patch(loc, offset, file.subarray(offset, end));
            expect(again.status === 204, `upload ${v}: retried chunk answered ${again.status}`);
          }
          if (end === size) {
            expect(res.status === 201, `upload ${v}: last chunk answered ${res.status}`);
            const video = await res.json();
            ids[v] = video.id;
            expect(video.status === 'ready' && video.publishState === 'ready', `upload ${v}: video ${video.status}/${video.publishState}`);
          } else expect(res.status === 204 && Number(res.headers.get('upload-offset')) === end, `upload ${v}: chunk at ${offset} answered ${res.status}`);
          offset = end;
        }
      }
    }));

    // 2. Viewers: Zipf over the videos, segments whole or by range, view reports.
    const rand = mulberry32(seed);
    const zipf = zipfSampler(videos, 1.0, rand);
    const plan = Array.from({ length: requests }, (_, i) => ({
      video: ids[zipf()], segment: Math.floor(rand() * 5), rendition: rand() < 0.7 ? '240p' : '360p', range: rand() < 0.66,
      pop: rand() < 0.5 ? 'pop-1' : 'pop-2', report: i % 5 === 0 ? `u${Math.floor(rand() * users)}` : null,
    }));
    const latencies = [];
    let cursor = 0;
    let segmentsOk = 0;
    let reports = 0;
    const pairs = new Set();
    const expected = new Map();
    const started = performance.now();
    await Promise.all(Array.from({ length: clients }, async () => {
      while (cursor < plan.length) {
        const p = plan[cursor++];
        const headers = { 'x-edge-pop': p.pop, ...(p.range ? { range: 'bytes=0-65535' } : {}) };
        let t = performance.now();
        const r = await fetch(`${base}/videos/${p.video}/${p.rendition}/segment-${p.segment}.ts`, { headers });
        const body = Buffer.from(await r.arrayBuffer());
        latencies.push(performance.now() - t);
        const size = Number((r.headers.get('content-range') ?? '').split('/')[1] || body.length);
        const key = `${p.video}/${p.rendition}/${p.segment}/${size}`;
        let want = expected.get(key);
        if (!want) expected.set(key, (want = segmentBytes(p.video, p.rendition, p.segment, size)));
        if (r.status === (p.range ? 206 : 200) && body.equals(p.range ? want.subarray(0, 65536) : want)) segmentsOk++;
        else problems.push(`segment ${p.video}/${p.rendition}/${p.segment}: status ${r.status} or wrong bytes`);
        if (p.report) {
          t = performance.now();
          const v = await fetch(`${base}/videos/${p.video}/views`, {
            method: 'POST', headers: { 'content-type': 'application/json' },
            body: JSON.stringify({ userId: p.report, watchMs: 40_000, eventId: `load-${reports}-${p.report}` }),
          });
          latencies.push(performance.now() - t);
          reports++;
          pairs.add(`${p.report}|${p.video}`);
          expect(v.status === 202, `view report: ${v.status}`);
        }
      }
    }));
    const seconds = (performance.now() - started) / 1000;

    // 3. Counts add up: the page's counts after aggregation, and /metrics.
    app.aggregateViews();
    let displayed = 0;
    for (const id of ids) displayed += (await (await fetch(`${base}/videos/${id}`)).json()).views;
    expect(displayed === pairs.size, `displayed views ${displayed}, expected ${pairs.size} distinct (user, video) pairs`);
    const metrics = await (await fetch(`${base}/metrics`)).text();
    const metric = (re) => Number(metrics.match(re)?.[1] ?? 0);
    const counted = metric(/^video_views_total\{result="counted"\} (\d+)$/m);
    const repeat = metric(/^video_views_total\{result="repeat"\} (\d+)$/m);
    const segReqs = metric(/^http_requests_total\{route="segment",status="200"\} (\d+)$/m) + metric(/^http_requests_total\{route="segment",status="206"\} (\d+)$/m);
    expect(counted === pairs.size && counted + repeat === reports, `metrics: ${counted} counted + ${repeat} repeat, sent ${reports} (${pairs.size} distinct)`);
    expect(segReqs === requests, `metrics count ${segReqs} segment requests, sent ${requests}`);
    const cdn = app.cdn.stats();
    return {
      clients,
      uploads: videos,
      requests: requests + reports,
      segments: segmentsOk,
      viewReports: reports,
      viewsCounted: counted,
      seconds: Math.round(seconds * 1000) / 1000,
      reqPerSec: Math.round((requests + reports) / seconds),
      p50Ms: Math.round(percentile(latencies, 50) * 100) / 100,
      p95Ms: Math.round(percentile(latencies, 95) * 100) / 100,
      p99Ms: Math.round(percentile(latencies, 99) * 100) / 100,
      edgeHitRatioPct: Math.round(cdn.edgeHitRatio * 1000) / 10,
      originRequests: cdn.origin.requests,
      problems,
    };
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
}
