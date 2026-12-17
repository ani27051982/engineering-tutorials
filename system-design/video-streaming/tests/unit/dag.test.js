/**
 * Unit tests for the transcode DAG scheduler: task graph, ordering,
 * priority classes, retries with backoff, leases and fencing.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { Heap, RENDITION_COST, TranscodeScheduler, backoffMs } from '../../src/dag.js';
import { VideoError, mulberry32 } from '../../src/errors.js';

const make = (options = {}) => {
  const clock = new ManualClock(0);
  const events = [];
  const s = new TranscodeScheduler({ clock, rand: mulberry32(3), onEvent: (e) => events.push(e), ...options });
  return { clock, s, events };
};

/** One worker runs every task to completion; returns the task names in order. */
function drain(s, clock, onTask = () => 'done') {
  const order = [];
  for (let t; (t = s.claim('w')) || s.nextDeadline() !== null;) {
    if (!t) {
      clock.set(s.nextDeadline());
      continue;
    }
    order.push(t.taskId.split('/').slice(1).join('/'));
    clock.advance(t.workMs);
    const outcome = onTask(t);
    if (outcome === 'done') s.complete(t.taskId, t.token);
    else if (outcome === 'fail') s.fail(t.taskId, t.token);
    else clock.advance(outcome); // a crash: no report, time passes
  }
  return order;
}

describe('TranscodeScheduler', () => {
  it('builds split, thumbnail, encode chunks, stitch per rendition and metadata', () => {
    const { s } = make();
    const plan = s.submit({ videoId: 'v1', durationMs: 70_000, renditions: ['240p', '720p'] });
    assert.deepEqual(plan, { videoId: 'v1', tasks: 11, chunks: 3, class: 'normal' });
    const kinds = s.tasksOf('v1').map((t) => t.id.slice(3));
    assert.deepEqual(kinds, ['split', 'thumbnail', 'encode/240p/0', 'encode/240p/1', 'encode/240p/2', 'stitch/240p',
      'encode/720p/0', 'encode/720p/1', 'encode/720p/2', 'stitch/720p', 'metadata']);
    // The last chunk is 10 s; encode cost is proportional to chunk length and rung.
    const work = Object.fromEntries(s.tasksOf('v1').map((t) => [t.id.slice(3), t.workMs]));
    assert.equal(work['encode/720p/0'], 30_000 * RENDITION_COST['720p']);
    assert.equal(work['encode/720p/2'], 10_000 * RENDITION_COST['720p']);
  });

  it('runs dependencies first, lowest rendition first, and is playable before it is ready', () => {
    const { s, clock, events } = make();
    s.submit({ videoId: 'v1', durationMs: 60_000, renditions: ['240p', '1080p'] });
    const order = drain(s, clock);
    assert.deepEqual(order, ['split', 'thumbnail', 'encode/240p/0', 'encode/240p/1', 'stitch/240p', 'encode/1080p/0', 'encode/1080p/1', 'stitch/1080p', 'metadata']);
    assert.deepEqual(events.map((e) => e.type), ['rendition_ready', 'playable', 'rendition_ready', 'ready']);
    const v = s.video('v1');
    assert.equal(v.status, 'ready');
    assert.ok(v.firstPlayableAt < v.readyAt);
  });

  it('a single-chunk video needs no stitch step', () => {
    const { s, clock } = make();
    s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    assert.deepEqual(drain(s, clock), ['split', 'thumbnail', 'encode/240p/0', 'metadata']);
  });

  it('chunks of one rendition run in parallel on many workers', () => {
    const { s } = make();
    s.submit({ videoId: 'v1', durationMs: 300_000, renditions: ['1080p'] });
    const split = s.claim('w0');
    s.complete(split.taskId, split.token);
    const claimed = [];
    for (let i = 0; i < 11; i++) claimed.push(s.claim(`w${i}`)?.taskId ?? null);
    // thumbnail + 10 chunks all runnable at once.
    assert.equal(claimed.filter(Boolean).length, 11);
    assert.equal(s.claim('w99'), null);
  });

  it('priority classes: popular and short uploads go first, long ones are never starved', () => {
    const { s } = make();
    s.submit({ videoId: 'long', durationMs: 900_000, renditions: ['240p'] });
    s.submit({ videoId: 'short', durationMs: 30_000, renditions: ['240p'] });
    s.submit({ videoId: 'star', durationMs: 900_000, renditions: ['240p'], popular: true });
    assert.equal(s.video('short').class, 'short');
    assert.equal(s.video('star').class, 'popular');
    const first = [];
    for (let i = 0; i < 3; i++) {
      const t = s.claim('w');
      first.push(t.videoId);
      s.complete(t.taskId, t.token);
    }
    assert.deepEqual(first, ['star', 'short', 'star']);
    // Over many picks the shares follow the 4:2:1 weights while all three are busy.
    const counts = { star: 0, short: 0, long: 0 };
    for (let i = 0; i < 14; i++) counts[s.claim('w').videoId]++;
    assert.ok(counts.long >= 1, 'the long video still gets work');
    assert.ok(counts.star > counts.long);
  });

  it('without priorities it is plain FIFO by readiness', () => {
    const { s } = make({ priorities: false });
    s.submit({ videoId: 'long', durationMs: 900_000, renditions: ['240p'] });
    s.submit({ videoId: 'star', durationMs: 30_000, renditions: ['240p'], popular: true });
    assert.equal(s.claim('w').videoId, 'long');
    assert.equal(s.video('star').class, 'fifo');
  });

  it('retries a failed attempt after a jittered backoff', () => {
    const { s, clock } = make();
    s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    const split = s.claim('w');
    const r = s.fail(split.taskId, split.token);
    assert.equal(r.accepted, true);
    assert.ok(r.retryAt >= 0 && r.retryAt <= 2000, String(r.retryAt));
    if (r.retryAt > 0) assert.equal(s.claim('w'), null, 'not before the backoff');
    clock.set(r.retryAt);
    const again = s.claim('w');
    assert.equal(again.taskId, split.taskId);
    assert.equal(again.attempt, 2);
  });

  it('a chunk failing every attempt drops its rendition; the video ships without it', () => {
    const { s, clock, events } = make({ maxAttempts: 3 });
    s.submit({ videoId: 'v1', durationMs: 60_000, renditions: ['240p', '720p'] });
    drain(s, clock, (t) => (t.taskId === 'v1/encode/720p/1' ? 'fail' : 'done'));
    const v = s.video('v1');
    assert.equal(v.status, 'ready');
    assert.deepEqual(v.renditions, { '240p': 'done', '720p': 'failed' });
    assert.ok(events.some((e) => e.type === 'rendition_failed' && e.rendition === '720p'));
    const tasks = Object.fromEntries(s.tasksOf('v1').map((t) => [t.id.slice(3), t]));
    assert.equal(tasks['encode/720p/1'].attempts, 3);
    assert.equal(tasks['stitch/720p'].state, 'skipped');
  });

  it('the video fails when every rendition fails, or the split fails', () => {
    const a = make({ maxAttempts: 2 });
    a.s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    drain(a.s, a.clock, (t) => (t.taskId.includes('encode') ? 'fail' : 'done'));
    assert.equal(a.s.video('v1').status, 'failed');
    assert.equal(a.events.at(-1).type, 'failed');

    const b = make({ maxAttempts: 2 });
    b.s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    const order = drain(b.s, b.clock, (t) => (t.taskId.endsWith('split') ? 'fail' : 'done'));
    assert.deepEqual(order, ['split', 'split'], 'nothing else runs');
    assert.equal(b.s.video('v1').status, 'failed');
  });

  it('a failed thumbnail is not fatal', () => {
    const { s, clock } = make({ maxAttempts: 1 });
    s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    drain(s, clock, (t) => (t.taskId.endsWith('thumbnail') ? 'fail' : 'done'));
    assert.equal(s.video('v1').status, 'ready');
  });

  it('a crashed worker: the lease expires, the task runs again, the old token is fenced', () => {
    const { s, clock } = make({ leaseMs: 10_000 });
    s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    const t1 = s.claim('w1');
    clock.advance(9_999);
    assert.equal(s.claim('w2'), null, 'still leased');
    clock.advance(1);
    const t2 = s.claim('w2');
    assert.equal(t2.taskId, t1.taskId);
    assert.notEqual(t2.token, t1.token);
    assert.equal(s.stats.leaseExpiries, 1);
    // The "crashed" worker was only paused and now reports: refused.
    assert.deepEqual(s.complete(t1.taskId, t1.token), { accepted: false });
    assert.equal(s.heartbeat(t1.taskId, t1.token), false);
    assert.deepEqual(s.complete(t2.taskId, t2.token), { accepted: true });
    assert.equal(s.stats.staleRejected, 1);
  });

  it('heartbeats keep a long task leased', () => {
    const { s, clock } = make({ leaseMs: 10_000 });
    s.submit({ videoId: 'v1', durationMs: 20_000, renditions: ['240p'] });
    const t = s.claim('w1');
    for (let i = 0; i < 5; i++) {
      clock.advance(6000);
      assert.equal(s.heartbeat(t.taskId, t.token), true);
    }
    assert.equal(s.stats.leaseExpiries, 0);
    assert.equal(s.complete(t.taskId, t.token).accepted, true);
  });

  it('rejects bad input and duplicate submissions', () => {
    const { s } = make();
    s.submit({ videoId: 'v1', durationMs: 1000, renditions: ['240p'] });
    assert.throws(() => s.submit({ videoId: 'v1', durationMs: 1000, renditions: ['240p'] }), (e) => e instanceof VideoError && e.status === 409);
    assert.throws(() => s.submit({ videoId: 'v2', durationMs: 0, renditions: ['240p'] }), (e) => e.status === 400);
    assert.throws(() => s.submit({ videoId: 'v3', durationMs: 1000, renditions: ['4k'] }), (e) => e.status === 400);
    assert.throws(() => s.video('nope'), (e) => e.status === 404);
  });
});

describe('backoff and heap', () => {
  it('full jitter stays within [0, min(cap, base * 2^(n-1))]', () => {
    const rand = mulberry32(1);
    for (let n = 1; n <= 10; n++) {
      for (let i = 0; i < 50; i++) {
        const d = backoffMs(n, { baseMs: 100, capMs: 5000 }, rand);
        assert.ok(d >= 0 && d <= Math.min(5000, 100 * 2 ** (n - 1)));
      }
    }
  });

  it('the heap pops in order', () => {
    const h = new Heap((a, b) => a < b);
    const rand = mulberry32(9);
    const xs = Array.from({ length: 200 }, () => Math.floor(rand() * 1000));
    for (const x of xs) h.push(x);
    const out = [];
    while (h.size > 0) out.push(h.pop());
    assert.deepEqual(out, [...xs].sort((a, b) => a - b));
    assert.equal(h.pop(), undefined);
  });
});
