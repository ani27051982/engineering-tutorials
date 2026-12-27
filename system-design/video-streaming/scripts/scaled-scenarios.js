/**
 * Deterministic scenarios for the "running it at scale" part of the lesson:
 * the transcode DAG, resumable uploads, the publishing state machine, view
 * counting, the tiered CDN, the feed, the capacity plan and the load
 * simulation. scenarios.js adds them to the golden files.
 *
 * @author Animesh Kumar Dubey
 */

import { scaleEstimate } from '../src/capacity.js';
import { ManualClock } from '../src/clock.js';
import { TranscodeScheduler } from '../src/dag.js';
import { VideoError, mulberry32 } from '../src/errors.js';
import { Catalog, FeedService } from '../src/feed.js';
import { PublishStateMachine } from '../src/publish.js';
import { buildApp } from '../src/index.js';
import { runAll } from '../src/simulation.js';
import { TieredCdn } from '../src/tiered-cdn.js';
import { UploadStore } from '../src/upload.js';
import { ViewCounter } from '../src/views.js';

const START = Date.UTC(2026, 2, 2, 9);

/** Calls fn and returns its result, or `error <status>` for a VideoError. */
function attempt(fn) {
  try {
    return fn();
  } catch (err) {
    if (err instanceof VideoError) return `error ${err.status}: ${err.message}`;
    throw err;
  }
}

/**
 * One 95-second upload through the DAG with one worker: the task order,
 * a failed chunk retried after a backoff, a crashed worker whose lease
 * expires, and its late completion refused. Then the order in which three
 * uploads of different classes are served.
 */
export function transcodeDagScenario() {
  const clock = new ManualClock(START);
  const events = [];
  const s = new TranscodeScheduler({ clock, rand: mulberry32(1), onEvent: (e) => events.push(`${(e.at - START) / 1000}s ${e.type}${e.rendition ? ` ${e.rendition}` : ''}`) });
  const plan = s.submit({ videoId: 'v1', durationMs: 95_000, renditions: ['240p', '480p'] });
  const log = [];
  let crashed = null;
  let failedOnce = false;
  for (let task; (task = s.claim('w1')) || s.nextDeadline() !== null;) {
    if (!task) {
      clock.set(s.nextDeadline());
      log.push(`${(clock.now() - START) / 1000}s nothing runnable: wait for the next deadline`);
      continue;
    }
    const name = task.taskId.slice(3);
    if (name === 'encode/240p/2' && task.attempt === 1) {
      crashed = task;
      log.push(`${(clock.now() - START) / 1000}s ${name} attempt 1: worker crashes, no heartbeat`);
      clock.advance(60_000);
      continue;
    }
    clock.advance(task.workMs);
    if (name === 'encode/480p/1' && !failedOnce) {
      failedOnce = true;
      const r = s.fail(task.taskId, task.token);
      log.push(`${(clock.now() - START) / 1000}s ${name} attempt ${task.attempt}: encoder error, retry at ${(r.retryAt - START) / 1000}s`);
      continue;
    }
    s.complete(task.taskId, task.token);
    log.push(`${(clock.now() - START) / 1000}s ${name} attempt ${task.attempt}: done (${task.workMs} ms)`);
  }
  const late = s.complete(crashed.taskId, crashed.token);
  log.push(`late completion from the crashed worker accepted: ${late.accepted}`);

  // Priority classes: dispatch order with smooth weighted round robin 4:2:1.
  const p = new TranscodeScheduler({ clock: new ManualClock(START), rand: mulberry32(1) });
  p.submit({ videoId: 'long', durationMs: 600_000, renditions: ['240p'] });
  p.submit({ videoId: 'short', durationMs: 30_000, renditions: ['240p'] });
  p.submit({ videoId: 'star', durationMs: 300_000, renditions: ['240p'], popular: true });
  // Each claimed task is finished at once, so newly runnable tasks join the queues.
  const order = [];
  for (let i = 0; i < 21; i++) {
    const t = p.claim('w');
    order.push(`${t.videoId} ${t.kind}${t.kind === 'encode' ? ` ${t.rendition}/${t.chunk}` : t.rendition ? ` ${t.rendition}` : ''}`);
    p.complete(t.taskId, t.token);
  }
  return { plan, tasks: s.tasksOf('v1').map((t) => `${t.id.slice(3)} ${t.state} x${t.attempts}`), log, events, stats: s.stats, video: s.video('v1'), priorityOrder: order };
}

/** A 1,000-byte resumable upload: a lost response, a resume, a wrong offset, a bad checksum. */
export function uploadScenario() {
  const store = new UploadStore({ clock: new ManualClock(START), maxBytes: 10_000 });
  const bytes = Buffer.from(Array.from({ length: 1000 }, (_, i) => i % 251));
  const steps = [];
  const record = (what, fn) => steps.push({ step: what, result: attempt(fn) });
  const s = store.create({ sizeBytes: 1000, metadata: { title: 'Demo' } });
  steps.push({ step: 'POST /uploads sizeBytes 1000', result: s });
  record('PATCH offset 0, 400 bytes', () => store.append(s.id, 0, bytes.subarray(0, 400)));
  record('PATCH offset 400, 400 bytes (stored, but the response is lost)', () => store.append(s.id, 400, bytes.subarray(400, 800)));
  record('PATCH offset 400 again (the retry)', () => store.append(s.id, 400, bytes.subarray(400, 800)));
  record('HEAD (after reconnecting)', () => store.head(s.id));
  record('PATCH offset 600 (a client that lost track)', () => store.append(s.id, 600, bytes.subarray(600, 1000)));
  record('PATCH offset 800 with a wrong checksum', () => store.append(s.id, 800, bytes.subarray(800), 'A'.repeat(43) + '='));
  record('PATCH offset 800, the last 200 bytes', () => store.append(s.id, 800, bytes.subarray(800)));
  for (const st of steps) if (st.result && typeof st.result === 'object' && 'metadata' in st.result) delete st.result.metadata;
  return { steps, stats: store.stats };
}

/** The state machine against duplicate, late and conflicting messages. */
export function publishScenario() {
  const clock = new ManualClock(START);
  const m = new PublishStateMachine({ clock });
  m.create('v1');
  const steps = [];
  const step = (event, stepId, extra = {}) => {
    clock.advance(1000);
    steps.push({ event, stepId, ...extra, result: attempt(() => m.apply('v1', { event, stepId, ...extra })) });
  };
  step('transcode_started', 'start:v1');
  step('transcode_finished', 'finished:v1');
  step('transcode_finished', 'finished:v1'); // redelivered: acknowledged, no change
  step('takedown', 'takedown:v1');
  step('transcode_finished', 'finished:v1:retry-2'); // a late message from a second run
  step('reinstate', 'appeal:v1', { expectedVersion: 3 }); // a moderator on a stale screen
  step('reinstate', 'appeal:v1:2', { expectedVersion: 4 });
  return { steps, final: m.get('v1'), stats: m.stats, removedContent: removedContent() };
}

/** One file through a takedown, new uploads of it, and an appeal (the in-process service, no HTTP). */
function removedContent() {
  const app = buildApp({ clock: new ManualClock(START), adminToken: 'admin' });
  const file = Buffer.from(Array.from({ length: 1000 }, (_, i) => i % 256));
  const oneByteOff = Buffer.from(file).fill(1, 0, 1);
  const upload = (body) => app.appendUpload(app.createUpload({ title: 'Clip', width: 640, height: 360, durationMs: 20_000, sizeBytes: body.length }).id, 0, body).video;
  const steps = [];
  const step = (what, fn) => {
    const v = fn();
    steps.push({ step: what, video: v.id, publishState: v.publishState, playable: v.playable, blockedFiles: app.blocked.size, ...(v.liveCopies ? { liveCopies: v.liveCopies } : {}) });
  };
  step('upload a file', () => upload(file));
  step('upload the same file again', () => upload(file));
  step('take the first video down', () => app.takedown('v1', 'admin'));
  step('upload the same file again', () => upload(file));
  step('upload it with one byte changed', () => upload(oneByteOff));
  step('reinstate the first video', () => app.reinstate('v1', 'admin'));
  step('upload the same file again', () => upload(file));
  step('reinstate the one blocked on arrival', () => app.reinstate('v3', 'admin'));
  return steps;
}

/** Dedupe rules, the displayed count before and after aggregation, hot-key fanout, adding a node. */
export function viewsScenario() {
  const clock = new ManualClock(START);
  const vc = new ViewCounter({ clock, nodes: ['cnt-0', 'cnt-1', 'cnt-2', 'cnt-3'], hot: { threshold: 100, windowMs: 1000, fanout: 8 } });
  const steps = [];
  const rec = (what, e) => steps.push({ step: what, result: vc.record({ durationMs: 600_000, ...e }) });
  rec('u1 watches 45 s', { eventId: 'e1', videoId: 'v1', userId: 'u1', watchMs: 45_000 });
  rec('the same report delivered again', { eventId: 'e1', videoId: 'v1', userId: 'u1', watchMs: 45_000 });
  clock.advance(10 * 60_000);
  rec('u1 again 10 minutes later', { eventId: 'e2', videoId: 'v1', userId: 'u1', watchMs: 120_000 });
  rec('u2 watches 8 s', { eventId: 'e3', videoId: 'v1', userId: 'u2', watchMs: 8_000 });
  rec('u3 watches 31 s', { eventId: 'e4', videoId: 'v1', userId: 'u3', watchMs: 31_000 });
  clock.advance(61 * 60_000);
  rec('u1 again 71 minutes after the first view', { eventId: 'e5', videoId: 'v1', userId: 'u1', watchMs: 50_000 });
  const beforeAggregate = { displayed: vc.count('v1'), exact: vc.exactCount('v1') };
  clock.advance(4000);
  const aggregation = vc.aggregate();
  const afterAggregate = vc.count('v1');

  // A viral video: 2,000 views in one second from different users.
  const hotRun = (hot) => {
    const c = new ViewCounter({ clock: new ManualClock(START), nodes: ['cnt-0', 'cnt-1', 'cnt-2', 'cnt-3'], hot });
    for (let i = 0; i < 2000; i++) c.record({ eventId: `h${i}`, videoId: 'viral', userId: `u${i}`, watchMs: 40_000 });
    c.aggregate();
    return { fanout: c.fanoutOf('viral'), writesPerNode: Object.values(c.nodeStats()).map((n) => n.writes), displayed: c.count('viral').views };
  };

  // Adding a counter node moves only the sub-counters it now owns.
  const r = new ViewCounter({ clock: new ManualClock(START), nodes: ['cnt-0', 'cnt-1', 'cnt-2', 'cnt-3'], fanout: 1, hot: null });
  for (let i = 0; i < 4000; i++) r.record({ eventId: `r${i}`, videoId: `v${i % 1000}`, userId: `u${i}`, watchMs: 40_000 });
  const before = r.exactCount('v7').views;
  const moved = r.addNode('cnt-4');
  r.aggregate();
  let total = 0;
  for (let i = 0; i < 1000; i++) total += r.count(`v${i}`).views;
  return {
    steps, beforeAggregate, aggregation, afterAggregate,
    hotKey: { oneSubCounter: hotRun(null), adaptiveFanout: hotRun({ threshold: 100, windowMs: 1000, fanout: 8 }) },
    addNode: { ...moved, movedPct: Math.round((1000 * moved.moved) / moved.total) / 10, idealPct: 20, v7Before: before, v7After: r.count('v7').views, totalAfter: total },
  };
}

/**
 * A cache-fill storm in miniature: 240 viewers on 12 edges ask for the
 * same new segment within 120 ms (one every 0.5 ms), first with no
 * collapsing, then collapsing at the shield, then at every tier. Plus
 * popularity-based placement on one edge.
 */
export function cdnTiersScenario() {
  const regions = { eu: ['eu-1', 'eu-2', 'eu-3', 'eu-4'], us: ['us-1', 'us-2', 'us-3', 'us-4'], ap: ['ap-1', 'ap-2', 'ap-3', 'ap-4'] };
  const pops = Object.values(regions).flat();
  const storm = (collapse) => {
    const cdn = new TieredCdn({ origin: () => 1_000_000, regions, edgeBytes: 64e6, regionalBytes: 256e6, shieldBytes: 1e9, collapse });
    const fb = [];
    for (let i = 0; i < 240; i++) fb.push(cdn.get('viral/240p/0', pops[i % pops.length], i / 2).firstByteMs);
    const st = cdn.stats();
    return { collapse, originFetches: st.origin.requests, shieldRequests: st.shield.requests, collapsed: st.shield.collapsed + st.regional.collapsed + st.edge.collapsed, maxFirstByteMs: Math.max(...fb) };
  };
  const place = (edgeAdmitAfter) => {
    // The edge holds two objects; long-tail videos come two at a time between plays of the hot one.
    const cdn = new TieredCdn({ origin: () => 1000, regions: { eu: ['eu-1'] }, edgeBytes: 2000, regionalBytes: 1e6, edgeAdmitAfter });
    const seq = ['hot', 'hot', 'tail-1', 'tail-2', 'hot', 'tail-3', 'tail-4', 'hot', 'tail-5', 'tail-6', 'hot'];
    const servedBy = seq.map((k, i) => `${k}:${cdn.get(k, 'eu-1', i * 1000).servedBy}`);
    return { edgeAdmitAfter, servedBy, edgeHitRatioPct: Math.round(cdn.stats().edge.hitRatio * 1000) / 10 };
  };
  return { storm: ['none', 'shield', 'all'].map(storm), placement: [place(1), place(2)] };
}

/** The home feed and up next, healthy, with one slow source, and with both slow. */
export function feedScenario() {
  const clock = new ManualClock(START);
  const catalog = new Catalog();
  const views = new Map();
  const blocked = new Set(['m3']);
  const add = (videoId, channel, category, hoursAgo, v) => {
    catalog.add({ videoId, title: videoId, channel, category, publishedAt: START - hoursAgo * 3_600_000 });
    views.set(videoId, v);
  };
  add('c1', 'cooking', 'food', 2, 300);
  add('c2', 'cooking', 'food', 30, 9000);
  add('c3', 'cooking', 'food', 1, 50);
  add('m1', 'music-daily', 'music', 5, 120_000);
  add('m2', 'music-daily', 'music', 50, 800_000);
  add('m3', 'music-daily', 'music', 3, 999_999); // blocked: never shown
  add('t1', 'tech-talks', 'tech', 10, 40_000);
  add('t2', 'tech-talks', 'tech', 0.5, 10);
  add('f1', 'street-food', 'food', 4, 250_000);
  const make = (latency) => {
    const f = new FeedService({ catalog, clock, views: (id) => views.get(id) ?? 0, visible: (id) => !blocked.has(id), budgetMs: 80, size: 6, latency });
    f.subscribe('u1', 'cooking');
    f.subscribe('u1', 'tech-talks');
    f.watched('u1', 'c3');
    return f;
  };
  const show = (r) => ({ items: r.items.map((i) => `${i.videoId} (${i.reason})`), degraded: r.degraded, fallbackItems: r.fallbackItems, sources: r.sources, elapsedMs: r.elapsedMs });
  return {
    healthy: show(make((s) => (s === 'subscriptions' ? 25 : 40)).home('u1')),
    popularSlow: show(make((s) => (s === 'popular' ? 400 : 25)).home('u1')),
    bothSlow: show(make(() => 500).home('u1')),
    newUser: show(make(() => 10).home('u9', { category: 'music' })),
    upNext: show(make(() => 10).upNext('c1', 'u1')),
  };
}

/** The capacity plan at YouTube scale, 10x and 100x. */
export function capacityAtScaleScenario() {
  return [1, 10, 100].map((factor) => scaleEstimate({ factor }));
}

/** All of the above, by golden file name. */
export function scaled() {
  return {
    transcode_dag: transcodeDagScenario(),
    upload: uploadScenario(),
    publish: publishScenario(),
    views: viewsScenario(),
    cdn_tiers: cdnTiersScenario(),
    feed: feedScenario(),
    capacity_at_scale: capacityAtScaleScenario(),
    load_test: runAll(),
  };
}
