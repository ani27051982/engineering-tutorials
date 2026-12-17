/**
 * Deterministic load simulation on a virtual clock (used by `make load-test`
 * and pinned by tests/regression/golden/load_test.json).
 *
 * It drives the REAL code with modelled workloads and models only what this
 * process cannot have: worker machines, networks and time.
 *
 *   (a) transcode: uploads (mostly short, a few hours long, some from
 *       popular creators) into TranscodeScheduler (dag.js) with a pool of
 *       workers that sometimes fail an attempt, crash, or pause past their
 *       lease. Compares whole-file jobs with chunked DAGs and FIFO with
 *       priority classes.
 *   (b) delivery: viewer sessions (Zipf popularity, one video going viral
 *       with a burst of viewers) playing through AbrController (abr.js) and
 *       TieredCdn (tiered-cdn.js). Compares edge-only, tiered without and
 *       with request collapsing, and popularity-based edge placement.
 *   (c) views: a stream of play reports (repeats, too-short plays,
 *       redelivered events, a viral video) into ViewCounter (views.js),
 *       with one sub-counter per video against adaptive fanout.
 *
 * Everything is seeded; the same inputs give the same numbers everywhere.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { AbrController } from './abr.js';
import { ManualClock } from './clock.js';
import { Heap, TranscodeScheduler } from './dag.js';
import { mulberry32 } from './errors.js';
import { bandwidth } from './hls.js';
import { percentile } from './metrics.js';
import { planRenditions } from './pipeline.js';
import { PublishStateMachine } from './publish.js';
import { encodeSegments, segmentTimeline } from './segmenter.js';
import { TieredCdn } from './tiered-cdn.js';
import { ViewCounter } from './views.js';

/**
 * Samples ranks 0..n-1 with P(rank k) proportional to 1 / (k+1)^s.
 * @param {number} n @param {number} s @param {() => number} rand
 * @returns {() => number}
 */
export function zipfSampler(n, s, rand) {
  const cdf = new Float64Array(n);
  let total = 0;
  for (let k = 0; k < n; k++) {
    total += 1 / (k + 1) ** s;
    cdf[k] = total;
  }
  return () => {
    const u = rand() * total;
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  };
}

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;
const pcts = (values, scale = 1, round = r1) => ({
  p50: round(percentile(values, 50) / scale), p95: round(percentile(values, 95) / scale), p99: round(percentile(values, 99) / scale),
});
/** Exponential inter-arrival time in ms for `perSec` events per second. */
const nextGap = (rand, perSec) => (-Math.log(1 - rand()) * 1000) / perSec;

// ---------------------------------------------------------------------------
// (a) Transcode
// ---------------------------------------------------------------------------

/** The modelled upload traffic and worker pool. */
export const TRANSCODE_WORKLOAD = Object.freeze({
  seed: 2026,
  uploadsPerSec: 1,
  durationSec: 600,
  workers: 720,
  // Upload lengths: mostly short clips, some talks, a few long streams.
  mix: Object.freeze([
    Object.freeze({ share: 0.7, minSec: 15, maxSec: 60 }),
    Object.freeze({ share: 0.25, minSec: 120, maxSec: 600 }),
    Object.freeze({ share: 0.05, minSec: 1200, maxSec: 3600 }),
  ]),
  share720p: 0.15, // sources that stop at 720p
  popularShare: 0.1,
  failRate: 0.03, // an attempt ends in an encoder error
  crashRate: 0.01, // the worker dies mid-task ...
  pausedShare: 0.5, // ... or (half the time) only pauses past its lease and comes back
  restartMs: 30_000,
  pauseMs: 90_000,
  leaseMs: 60_000,
  heartbeatMs: 20_000,
  maxAttempts: 4,
  tickMs: 1000,
});

/** The transcode configurations compared. */
export const TRANSCODE_CONFIGS = Object.freeze([
  Object.freeze({ name: 'whole file per rendition, FIFO', chunkMs: Infinity, priorities: false }),
  Object.freeze({ name: 'chunked 30 s, FIFO', chunkMs: 30_000, priorities: false }),
  Object.freeze({ name: 'chunked 30 s, priority classes', chunkMs: 30_000, priorities: true }),
]);

/** The uploads, identical for every configuration. */
export function transcodeUploads(w = TRANSCODE_WORKLOAD) {
  const rand = mulberry32(w.seed);
  const out = [];
  let t = 0;
  for (let i = 1; ; i++) {
    t += nextGap(rand, w.uploadsPerSec);
    if (t >= w.durationSec * 1000) break;
    let u = rand();
    let kind = w.mix[w.mix.length - 1];
    for (const m of w.mix) {
      if (u < m.share) {
        kind = m;
        break;
      }
      u -= m.share;
    }
    const durationMs = Math.round((kind.minSec + rand() * (kind.maxSec - kind.minSec)) * 1000);
    const height = rand() < w.share720p ? 720 : 1080;
    const renditions = planRenditions({ width: (height * 16) / 9, height }).map((r) => r.name);
    out.push({ at: Math.round(t), videoId: `up${i}`, durationMs, renditions, popular: rand() < w.popularShare });
  }
  return out;
}

/**
 * Runs one transcode configuration.
 * @param {{name: string, chunkMs: number, priorities: boolean}} config
 * @param {object} [workload]
 * @returns {object} the row for the results table
 */
export function simulateTranscode(config, workload = TRANSCODE_WORKLOAD) {
  const w = workload;
  const uploads = transcodeUploads(w);
  const clock = new ManualClock(0);
  const rand = mulberry32(w.seed + 1);
  const times = new Map(); // videoId -> {submit, playable, ready, failed}
  let finished = 0;
  const publish = new PublishStateMachine({ clock });
  const sched = new TranscodeScheduler({
    clock, chunkMs: config.chunkMs, priorities: config.priorities, leaseMs: w.leaseMs, maxAttempts: w.maxAttempts, rand: mulberry32(w.seed + 2),
    onEvent: (e) => {
      const rec = times.get(e.videoId);
      if (e.type === 'playable') rec.playable = e.at;
      if (e.type === 'ready') {
        rec.ready = e.at;
        finished++;
        publish.apply(e.videoId, { event: 'transcode_finished', stepId: `finished:${e.videoId}` });
      }
      if (e.type === 'failed') {
        rec.failed = e.at;
        finished++;
        publish.apply(e.videoId, { event: 'transcode_failed', stepId: `failed:${e.videoId}` });
      }
    },
  });
  const events = new Heap((a, b) => a.t < b.t || (a.t === b.t && a.seq < b.seq));
  let seq = 0;
  const push = (e) => events.push({ ...e, seq: ++seq });
  for (const u of uploads) push({ t: u.at, type: 'upload', upload: u });
  push({ t: 0, type: 'tick' });
  const idle = [];
  for (let i = w.workers - 1; i >= 0; i--) idle.push(`w${i}`);
  let busyMs = 0;
  let lastT = 0;

  const start = (worker, t) => {
    const task = sched.claim(worker);
    if (!task) {
      idle.push(worker);
      return;
    }
    const work = Math.max(1, Math.round(task.workMs * (0.85 + 0.3 * rand())));
    const r = rand();
    let end;
    let type;
    if (r < w.crashRate) {
      end = t + Math.round(work * rand());
      type = rand() < w.pausedShare ? 'pause' : 'crash';
    } else if (r < w.crashRate + w.failRate) {
      end = t + Math.round(work * rand());
      type = 'fail';
    } else {
      end = t + work;
      type = 'done';
    }
    busyMs += end - t;
    for (let hb = t + w.heartbeatMs; hb < end; hb += w.heartbeatMs) push({ t: hb, type: 'heartbeat', task });
    push({ t: end, type, worker, task });
  };
  const wake = (t) => {
    while (idle.length > 0 && sched.runnable > 0) start(idle.pop(), t);
  };

  while (events.size > 0 && finished < uploads.length) {
    const e = events.pop();
    clock.set(e.t);
    lastT = e.t;
    switch (e.type) {
      case 'upload': {
        const u = e.upload;
        times.set(u.videoId, { submit: e.t, durationMs: u.durationMs, popular: u.popular, playable: null, ready: null, failed: null });
        publish.create(u.videoId);
        publish.apply(u.videoId, { event: 'transcode_started', stepId: `start:${u.videoId}` });
        sched.submit(u);
        break;
      }
      case 'heartbeat':
        sched.heartbeat(e.task.taskId, e.task.token);
        break;
      case 'done':
        sched.complete(e.task.taskId, e.task.token);
        idle.push(e.worker);
        break;
      case 'fail':
        sched.fail(e.task.taskId, e.task.token);
        idle.push(e.worker);
        break;
      case 'crash':
        push({ t: e.t + w.restartMs, type: 'restart', worker: e.worker });
        break;
      case 'pause':
        // Comes back after its lease ran out and reports the old task: fenced.
        push({ t: e.t + w.pauseMs, type: 'resume', worker: e.worker, task: e.task });
        break;
      case 'resume':
        sched.complete(e.task.taskId, e.task.token);
        idle.push(e.worker);
        break;
      case 'restart':
        idle.push(e.worker);
        break;
      case 'tick':
        sched.poll();
        push({ t: e.t + w.tickMs, type: 'tick' });
        break;
      default:
        throw new Error(`unknown event ${e.type}`);
    }
    wake(e.t);
  }

  const all = [...times.values()];
  const ready = all.filter((r) => r.ready !== null);
  const readyS = ready.map((r) => r.ready - r.submit);
  const playableS = all.filter((r) => r.playable !== null).map((r) => r.playable - r.submit);
  const shortS = ready.filter((r) => !r.popular && r.durationMs <= 60_000).map((r) => r.ready - r.submit);
  const popularS = ready.filter((r) => r.popular).map((r) => r.ready - r.submit);
  const longS = ready.filter((r) => r.durationMs > 600_000).map((r) => r.ready - r.submit);
  const s = sched.stats;
  const videoMinutes = all.reduce((a, r) => a + r.durationMs, 0) / 60_000;
  const states = {};
  for (const id of times.keys()) {
    const st = publish.get(id).state;
    states[st] = (states[st] ?? 0) + 1;
  }
  return {
    config: config.name,
    videos: all.length,
    ready: ready.length,
    failed: all.length - ready.length,
    publishStates: states,
    readyS: pcts(readyS, 1000),
    playableS: pcts(playableS, 1000),
    shortReadyP50S: r1(percentile(shortS, 50) / 1000),
    popularReadyP50S: r1(percentile(popularS, 50) / 1000),
    longReadyP50S: r1(percentile(longS, 50) / 1000),
    attempts: s.claims,
    failedAttempts: s.failedAttempts,
    leaseExpiries: s.leaseExpiries,
    staleRejected: s.staleRejected,
    errorRatePct: r2((100 * (s.failedAttempts + s.leaseExpiries)) / s.claims),
    utilisationPct: r1((100 * busyMs) / (w.workers * lastT)),
    makespanS: Math.round(lastT / 1000),
    throughputVideoMinPerMin: r1(videoMinutes / (lastT / 60_000)),
  };
}

// ---------------------------------------------------------------------------
// (b) Delivery
// ---------------------------------------------------------------------------

/** The modelled viewers and CDN. */
export const DELIVERY_WORKLOAD = Object.freeze({
  seed: 7,
  videos: 2000,
  videoSec: 60,
  zipfS: 1.1,
  sessionsPerSec: 60,
  warmupSec: 30, // caches fill; nothing is measured
  durationSec: 150,
  viralAtSec: 70, // a new video goes viral: a burst of viewers from a notification ...
  viralBurst: 1000,
  viralBurstSec: 1,
  viralShare: 0.3, // ... then 30% of all new sessions
  continueProb: 0.9, // chance a viewer watches the next segment
  regions: 3,
  popsPerRegion: 4,
  edgeMiB: 192,
  regionalMiB: 4096,
  shieldMiB: 16384,
  originConcurrency: 40, // concurrent origin fetches before it answers 503
  clientMedianKbps: 5000,
  dipProb: 0.05, // a segment downloads during a network dip (cell handover, a tunnel) ...
  dipFactor: 0.2, // ... at a fifth of the usual rate
  maxBufferMs: 30_000,
  retryBaseMs: 200,
  maxRetries: 6,
});

/** The delivery configurations compared. */
export const DELIVERY_CONFIGS = Object.freeze([
  Object.freeze({ name: 'edges -> origin', regional: false, shield: false, collapse: 'none', edgeAdmitAfter: 1 }),
  Object.freeze({ name: 'edge + regional + shield', regional: true, shield: true, collapse: 'none', edgeAdmitAfter: 1 }),
  Object.freeze({ name: '+ collapsing at the shield', regional: true, shield: true, collapse: 'shield', edgeAdmitAfter: 1 }),
  Object.freeze({ name: '+ popularity-based edge placement', regional: true, shield: true, collapse: 'shield', edgeAdmitAfter: 2 }),
]);

/** The viewer sessions, identical for every configuration. */
export function viewerSessions(w = DELIVERY_WORKLOAD) {
  const rand = mulberry32(w.seed);
  const zipf = zipfSampler(w.videos, w.zipfS, rand);
  const pops = [];
  for (let r = 0; r < w.regions; r++) for (let p = 0; p < w.popsPerRegion; p++) pops.push(`r${r}-pop${p}`);
  const segments = Math.ceil(w.videoSec / 4);
  const sessions = [];
  const make = (at, video) => {
    let watch = 1;
    while (watch < segments && rand() < w.continueProb) watch++;
    // Log-normal access speed around the median (Box-Muller for the normal draw).
    const n = Math.sqrt(-2 * Math.log(1 - rand())) * Math.cos(2 * Math.PI * rand());
    const kbps = Math.min(50_000, Math.max(400, Math.round(w.clientMedianKbps * Math.exp(0.7 * n))));
    sessions.push({ at: Math.round(at), video, pop: pops[Math.floor(rand() * pops.length)], kbps, watch, user: `u${Math.floor(rand() * 5000)}` });
  };
  let t = 0;
  const viralAt = w.viralAtSec * 1000;
  for (;;) {
    t += nextGap(rand, w.sessionsPerSec);
    if (t >= w.durationSec * 1000) break;
    const viral = t >= viralAt && rand() < w.viralShare;
    make(t, viral ? 'viral' : `v${zipf()}`);
  }
  for (let i = 0; i < w.viralBurst; i++) make(viralAt + rand() * w.viralBurstSec * 1000, 'viral');
  sessions.sort((a, b) => a.at - b.at);
  return { sessions, pops, segments };
}

/**
 * Runs one delivery configuration.
 * @param {{name: string, regional: boolean, shield: boolean, collapse: string, edgeAdmitAfter: number}} config
 * @param {object} [workload]
 * @returns {object} the row for the results table
 */
export function simulateDelivery(config, workload = DELIVERY_WORKLOAD) {
  const w = workload;
  const { sessions, pops, segments } = viewerSessions(w);
  const rand = mulberry32(w.seed + 1);
  const timeline = segmentTimeline(w.videoSec * 1000);
  const ladder = planRenditions({ width: 1920, height: 1080 });
  const videoCache = new Map();
  const renditionsOf = (video) => {
    let r = videoCache.get(video);
    if (!r) {
      r = ladder.map((rung) => {
        const segs = encodeSegments(video, rung, timeline);
        return { name: rung.name, bandwidth: bandwidth(segs).peak, segments: segs };
      });
      videoCache.set(video, r);
    }
    return r;
  };
  const sizeOf = (key) => {
    const [video, name, index] = key.split('/');
    return renditionsOf(video).find((r) => r.name === name)?.segments[Number(index)]?.bytes ?? null;
  };
  const regions = {};
  for (const p of pops) (regions[p.split('-')[0]] ??= []).push(p);
  const MiB = 2 ** 20;
  const cdn = new TieredCdn({
    origin: sizeOf, regions, edgeBytes: w.edgeMiB * MiB, regionalBytes: config.regional ? w.regionalMiB * MiB : 0,
    shieldBytes: config.shield ? w.shieldMiB * MiB : 0, collapse: config.collapse, edgeAdmitAfter: config.edgeAdmitAfter,
    originConcurrency: w.originConcurrency,
  });

  const events = new Heap((a, b) => a.t < b.t || (a.t === b.t && a.seq < b.seq));
  let seq = 0;
  sessions.forEach((s) => events.push({ t: s.at, seq: ++seq, s }));
  const firstByte = [];
  const startup = [];
  const viralStartup = [];
  let requests = 0;
  let errors = 0;
  let stallMs = 0;
  let playedMs = 0;
  let abandoned = 0;
  let bits = 0;
  let measuring = w.warmupSec === 0;
  while (events.size > 0) {
    const { t, s } = events.pop();
    if (!measuring && t >= w.warmupSec * 1000) {
      // Warm-up over: caches keep their content, counters start from zero.
      measuring = true;
      cdn.resetStats();
      firstByte.length = 0;
      startup.length = 0;
      viralStartup.length = 0;
      requests = 0;
      errors = 0;
      stallMs = 0;
      playedMs = 0;
      abandoned = 0;
      bits = 0;
    }
    if (!s.abr) {
      const rs = renditionsOf(s.video);
      Object.assign(s, { abr: new AbrController({ renditions: rs.map(({ name, bandwidth: b }) => ({ name, bandwidth: b })) }), rs, i: 0, buffer: 0, playing: false, current: null, retries: 0, played: 0 });
    }
    const choice = s.abr.choose({ bufferMs: s.buffer, current: s.current });
    s.current = choice;
    const name = s.abr.renditions[choice].name;
    const seg = s.rs.find((r) => r.name === name).segments[s.i];
    requests++;
    const res = cdn.get(`${s.video}/${name}/${s.i}`, s.pop, t);
    let elapsed;
    if (!res.ok) {
      // 503 from an overloaded origin: back off (full jitter) and try again.
      errors++;
      s.retries++;
      elapsed = 50 + Math.round(rand() * w.retryBaseMs * 2 ** Math.min(s.retries, 6));
      if (s.playing) {
        if (elapsed > s.buffer) {
          stallMs += elapsed - s.buffer;
          s.buffer = 0;
        } else s.buffer -= elapsed;
      }
      if (s.retries > w.maxRetries) {
        abandoned++;
        continue;
      }
      events.push({ t: t + elapsed, seq: ++seq, s });
      continue;
    }
    s.retries = 0;
    // Network jitter: each round trip takes 80% to 140% of its nominal time.
    const fbMs = Math.round(res.firstByteMs * (0.8 + 0.6 * rand()));
    firstByte.push(fbMs);
    const rate = s.kbps * (0.7 + 0.6 * rand()) * (rand() < w.dipProb ? w.dipFactor : 1);
    const dl = Math.max(1, Math.round(fbMs + (res.bytes * 8) / rate));
    if (s.playing) {
      if (dl > s.buffer) {
        stallMs += dl - s.buffer;
        s.buffer = 0;
      } else s.buffer -= dl;
    }
    let now = t + dl;
    s.buffer += seg.durationMs;
    if (!s.playing) {
      s.playing = true; // start after one segment
      startup.push(now - s.at);
      if (s.video === 'viral') viralStartup.push(now - s.at);
    }
    s.abr.estimator.sample((res.bytes * 8) / dl);
    bits += res.bytes * 8;
    playedMs += seg.durationMs;
    s.i++;
    if (s.i >= Math.min(s.watch, segments)) continue;
    if (s.buffer + seg.durationMs > w.maxBufferMs) {
      const idleMs = s.buffer + seg.durationMs - w.maxBufferMs;
      s.buffer -= idleMs;
      now += idleMs;
    }
    events.push({ t: now, seq: ++seq, s });
  }
  const st = cdn.stats();
  let viralOrigin = 0;
  for (const [k, n] of cdn.originByKey) if (k.startsWith('viral/')) viralOrigin += n;
  const pct = (x) => (x === null ? null : r1(100 * x));
  return {
    config: config.name,
    sessions: sessions.length,
    segmentRequests: requests,
    throughputRps: Math.round(requests / (w.durationSec - w.warmupSec)),
    errors,
    errorRatePct: r2((100 * errors) / requests),
    abandoned,
    firstByteMs: pcts(firstByte, 1, Math.round),
    startupMs: pcts(startup, 1, Math.round),
    viralStartupMs: pcts(viralStartup, 1, Math.round),
    rebufferRatioPct: r2((100 * stallMs) / (playedMs + stallMs)),
    averageKbps: Math.round(bits / playedMs),
    hitRatioPct: { edge: pct(st.edge.hitRatio), regional: st.regional ? pct(st.regional.hitRatio) : null, shield: st.shield ? pct(st.shield.hitRatio) : null },
    edgeNotAdmitted: st.edge.notAdmitted,
    collapsed: (st.shield?.collapsed ?? 0) + (st.regional?.collapsed ?? 0) + st.edge.collapsed,
    originRequests: st.origin.requests,
    deliveredGB: r2(bits / 8 / 1e9),
    originGB: r2(st.origin.bytes / 1e9),
    offloadPct: r1(100 * (1 - st.origin.bytes / (bits / 8))),
    originRefused: st.origin.refused,
    viralOriginFetches: viralOrigin,
  };
}

// ---------------------------------------------------------------------------
// (c) Views
// ---------------------------------------------------------------------------

/** The modelled play reports. */
export const VIEWS_WORKLOAD = Object.freeze({
  seed: 11,
  eventsPerSec: 20_000,
  durationSec: 30,
  videos: 50_000,
  zipfS: 1.0,
  viralShare: 0.3,
  users: 200_000,
  tooShortShare: 0.2,
  redeliveredShare: 0.01,
  nodes: 8,
  aggregateEveryMs: 10_000,
  snapshotAtMs: 25_000, // compare the page's count with the exact one here
});

/** The view-counter configurations compared. */
export const VIEWS_CONFIGS = Object.freeze([
  Object.freeze({ name: '1 sub-counter per video', fanout: 1, hot: null }),
  Object.freeze({ name: 'hot videos get 16 sub-counters', fanout: 1, hot: Object.freeze({ threshold: 200, windowMs: 1000, fanout: 16 }) }),
]);

/**
 * Runs one view-counter configuration.
 * @param {{name: string, fanout: number, hot: object|null}} config
 * @param {object} [workload]
 * @returns {object} the row for the results table
 */
export function simulateViews(config, workload = VIEWS_WORKLOAD) {
  const w = workload;
  const rand = mulberry32(w.seed);
  const zipf = zipfSampler(w.videos, w.zipfS, rand);
  const clock = new ManualClock(0);
  const nodes = Array.from({ length: w.nodes }, (_, i) => `cnt-${i}`);
  const vc = new ViewCounter({ clock, nodes, fanout: config.fanout, hot: config.hot });
  const counted = new Map(); // video -> event times of counted views, in order
  const lags = [];
  const visible = new Map(); // video -> how many of its counted views are visible
  const redeliver = [];
  let lastWrites = new Map(nodes.map((n) => [n, 0]));
  let peakNodeWrites = 0;
  let nextAggregate = w.aggregateEveryMs;
  let nextSecond = 1000;
  let snapshot = null;
  const aggregate = (t) => {
    clock.set(t);
    vc.aggregate();
    for (const [video, times] of counted) {
      const shown = vc.count(video).views;
      for (let k = visible.get(video) ?? 0; k < shown; k++) lags.push(t - times[k]);
      visible.set(video, shown);
    }
  };
  const second = () => {
    const ns = vc.nodeStats();
    for (const n of nodes) {
      peakNodeWrites = Math.max(peakNodeWrites, ns[n].writes - lastWrites.get(n));
    }
    lastWrites = new Map(nodes.map((n) => [n, ns[n].writes]));
  };
  let t = 0;
  let id = 0;
  const end = w.durationSec * 1000;
  for (;;) {
    t += nextGap(rand, w.eventsPerSec);
    while (redeliver.length > 0 && redeliver[0].t <= t) {
      const e = redeliver.shift();
      clock.set(e.t);
      vc.record(e.event);
    }
    while (nextSecond <= Math.min(t, end)) {
      second();
      nextSecond += 1000;
    }
    while (nextAggregate <= Math.min(t, end)) {
      aggregate(nextAggregate);
      nextAggregate += w.aggregateEveryMs;
    }
    if (snapshot === null && t >= w.snapshotAtMs) {
      clock.set(w.snapshotAtMs);
      const ex = vc.exactCount('viral');
      snapshot = { atS: w.snapshotAtMs / 1000, displayed: vc.count('viral').views, exact: ex.views, exactReadCost: ex.nodeReads };
    }
    if (t >= end) break;
    clock.set(t);
    const video = rand() < w.viralShare ? 'viral' : `v${zipf()}`;
    const event = {
      eventId: `e${++id}`, videoId: video, userId: `u${Math.floor(rand() * w.users)}`,
      watchMs: rand() < w.tooShortShare ? Math.floor(rand() * 20_000) : 30_000 + Math.floor(rand() * 300_000), durationMs: 600_000,
    };
    const r = vc.record(event);
    if (r.counted) {
      const list = counted.get(video) ?? [];
      list.push(t);
      counted.set(video, list);
    }
    // At-least-once delivery: a few reports arrive a second time, 1-5 s later.
    if (rand() < w.redeliveredShare) redeliver.push({ t: t + 1000 + rand() * 4000, event });
  }
  if (vc.pendingViews() > 0) aggregate(nextAggregate); // the last scheduled run
  const s = vc.stats;
  return {
    config: config.name,
    reports: s.received,
    counted: s.counted,
    repeat: s.repeat,
    tooShort: s.tooShort,
    duplicateEvents: s.duplicateEvent,
    busiestNodeWritesPerSec: peakNodeWrites,
    meanNodeWritesPerSec: Math.round(s.received / w.durationSec / w.nodes),
    viralFanout: vc.fanoutOf('viral'),
    viralAtSnapshot: snapshot,
    viralFinal: vc.count('viral').views,
    lagS: pcts(lags, 1000),
  };
}

/**
 * Runs every configuration of the three simulations.
 * @returns {{transcode: object, delivery: object, views: object}}
 */
export function runAll() {
  return {
    transcode: { workload: { ...TRANSCODE_WORKLOAD }, results: TRANSCODE_CONFIGS.map((c) => simulateTranscode(c)) },
    delivery: { workload: { ...DELIVERY_WORKLOAD }, results: DELIVERY_CONFIGS.map((c) => simulateDelivery(c)) },
    views: { workload: { ...VIEWS_WORKLOAD }, results: VIEWS_CONFIGS.map((c) => simulateViews(c)) },
  };
}
