/**
 * The transcode DAG at scale: split, encode chunks in parallel, stitch,
 * thumbnail, metadata; priority queues; leases that survive worker crashes.
 *
 * pipeline.js runs one job per rendition. That is fine for a 10-second
 * clip, but a 60-minute 1080p upload is an hour of encoding on one worker.
 * Large platforms split the source into chunks on keyframes and encode
 * the chunks of every rendition in parallel on a big worker pool:
 *
 *                  +--> encode 240p chunk 0..n --> stitch 240p --+
 *   split (scene / +--> encode 360p chunk 0..n --> stitch 360p --+
 *   keyframe cut) -+        ...                                   +--> metadata (playlists,
 *                  +--> encode 1080p chunk 0..n --> stitch 1080p -+     renditions) = ready
 *                  +--> thumbnail ------------------------------------+
 *
 * A task becomes runnable when every task it depends on is done. Each
 * stitched rendition is published at once (the video is playable after
 * the lowest one), and the metadata step marks the video ready.
 *
 * Queues. With priorities on, ready tasks wait in one queue per class
 * (`popular` creators, `short` videos, `normal`), and the dispatcher picks
 * among non-empty classes by smooth weighted round robin (4:2:1 by
 * default). Popular and short uploads go first, but a long video is never
 * starved: it still gets one pick in seven. Inside a class, older videos
 * go first and, within a video, the lowest rendition first.
 *
 * Leases. `claim()` hands a task to a worker with a lease (`leaseMs`) and a
 * fencing token. A live worker extends the lease with `heartbeat()`. A
 * worker that crashes stops heartbeating; when its lease expires the task
 * is queued again (that attempt counts) and gets a new token. If the
 * "crashed" worker was only paused (a long GC, a network partition) and
 * later reports completion, its old token is refused: the task cannot be
 * completed twice, and the result of the newer attempt wins.
 *
 * Failures. A failed attempt is retried after an exponential backoff with
 * full jitter (so a burst of failures does not retry in lockstep), up to
 * `maxAttempts`. A chunk that still fails drops its whole rendition (the
 * video ships without it); a failed split, or every rendition failing,
 * fails the video.
 *
 * Time comes only from the clock, so the load simulation drives this exact
 * code on a virtual clock.
 * @module dag
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { VideoError, mulberry32 } from './errors.js';

/**
 * Seconds of worker time to encode one second of video, per rendition (a
 * worker being a few cores; 1080p at about real time).
 */
export const RENDITION_COST = Object.freeze({ '240p': 0.12, '360p': 0.2, '480p': 0.35, '720p': 0.65, '1080p': 1.0 });

/** Default weights of the priority classes. */
export const CLASS_WEIGHTS = Object.freeze({ popular: 4, short: 2, normal: 1 });

/** A binary min-heap ordered by `less(a, b)`. */
export class Heap {
  /** @param {(a: any, b: any) => boolean} less */
  constructor(less) {
    this.less = less;
    this.items = [];
  }

  get size() {
    return this.items.length;
  }

  peek() {
    return this.items[0];
  }

  push(x) {
    const a = this.items;
    a.push(x);
    let i = a.length - 1;
    while (i > 0) {
      const p = (i - 1) >> 1;
      if (!this.less(a[i], a[p])) break;
      [a[i], a[p]] = [a[p], a[i]];
      i = p;
    }
  }

  pop() {
    const a = this.items;
    if (a.length === 0) return undefined;
    const top = a[0];
    const last = a.pop();
    if (a.length > 0) {
      a[0] = last;
      let i = 0;
      for (;;) {
        const l = 2 * i + 1;
        const r = l + 1;
        let m = i;
        if (l < a.length && this.less(a[l], a[m])) m = l;
        if (r < a.length && this.less(a[r], a[m])) m = r;
        if (m === i) break;
        [a[i], a[m]] = [a[m], a[i]];
        i = m;
      }
    }
    return top;
  }
}

/**
 * Full-jitter exponential backoff: uniform in [0, min(cap, base * 2^(attempt-1))].
 * @param {number} attempt 1 for the first retry
 * @param {{baseMs: number, capMs: number}} policy
 * @param {() => number} rand
 * @returns {number} ms
 */
export function backoffMs(attempt, { baseMs, capMs }, rand) {
  return Math.round(rand() * Math.min(capMs, baseMs * 2 ** (attempt - 1)));
}

/** Schedules the transcode DAG of many videos over a pool of workers. */
export class TranscodeScheduler {
  /** @type {Map<string, object>} */
  #tasks = new Map();
  /** @type {Map<string, object>} */
  #videos = new Map();
  /** class name -> Heap of task ids */
  #queues = new Map();
  /** smooth weighted round robin state */
  #current = new Map();
  /** Heap of {at, id} for tasks waiting out a backoff */
  #delayed = new Heap((a, b) => a.at < b.at);
  /** Heap of {at, id, token} lease deadlines (stale entries skipped) */
  #leases = new Heap((a, b) => a.at < b.at);
  #seq = 0;
  #tokens = 0;
  #videoSeq = 0;

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {number} [options.chunkMs=30000] chunk length; Infinity = one chunk per rendition (no split)
   * @param {number} [options.leaseMs=60000]
   * @param {number} [options.maxAttempts=4]
   * @param {{baseMs: number, capMs: number}} [options.backoff]
   * @param {boolean} [options.priorities=true] false = one FIFO queue
   * @param {number} [options.shortMs=60000] uploads up to this long are "short"
   * @param {Record<string, number>} [options.weights]
   * @param {() => number} [options.rand] jitter source
   * @param {(e: {type: string, videoId: string, rendition?: string, at: number}) => void} [options.onEvent]
   */
  constructor({
    clock = systemClock, chunkMs = 30_000, leaseMs = 60_000, maxAttempts = 4, backoff = { baseMs: 2000, capMs: 60_000 },
    priorities = true, shortMs = 60_000, weights = CLASS_WEIGHTS, rand = mulberry32(7), onEvent = () => {},
  } = {}) {
    if (!(chunkMs > 0)) throw new RangeError('chunkMs must be positive');
    Object.assign(this, { clock, chunkMs, leaseMs, maxAttempts, backoff, priorities, shortMs, weights, rand, onEvent });
    for (const cls of priorities ? Object.keys(weights) : ['fifo']) {
      this.#queues.set(cls, new Heap((a, b) => this.#before(a, b)));
      this.#current.set(cls, 0);
    }
    this.stats = { claims: 0, completed: 0, failedAttempts: 0, retries: 0, leaseExpiries: 0, staleRejected: 0, failedTasks: 0, heartbeats: 0 };
  }

  #before(a, b) {
    const x = this.#tasks.get(a);
    const y = this.#tasks.get(b);
    if (!this.priorities) return x.readySeq < y.readySeq;
    // Older video first, then the lowest rendition, then chunk order.
    return (x.videoSeq - y.videoSeq || x.rank - y.rank || x.chunk - y.chunk || x.readySeq - y.readySeq) < 0;
  }

  /**
   * Adds a video's DAG.
   * @param {{videoId: string, durationMs: number, renditions: string[], popular?: boolean}} input
   * @returns {{videoId: string, tasks: number, chunks: number, class: string}}
   * @throws {VideoError} 400 bad input, 409 already submitted
   */
  submit({ videoId, durationMs, renditions, popular = false }) {
    if (this.#videos.has(videoId)) throw new VideoError(409, `video ${videoId} already submitted`);
    if (!Number.isInteger(durationMs) || durationMs <= 0) throw new VideoError(400, 'durationMs must be a positive integer');
    if (!Array.isArray(renditions) || renditions.length === 0 || renditions.some((r) => !(r in RENDITION_COST))) {
      throw new VideoError(400, 'renditions must be a non-empty list of known rungs');
    }
    const now = this.clock.now();
    const cls = !this.priorities ? 'fifo' : popular ? 'popular' : durationMs <= this.shortMs ? 'short' : 'normal';
    const chunks = Number.isFinite(this.chunkMs) ? Math.ceil(durationMs / this.chunkMs) : 1;
    const chunkLen = Number.isFinite(this.chunkMs) ? this.chunkMs : durationMs;
    const video = {
      videoId, durationMs, cls, videoSeq: ++this.#videoSeq, submittedAt: now, firstPlayableAt: null, readyAt: null, failedAt: null,
      status: 'processing', renditions: new Map(renditions.map((r) => [r, 'processing'])), taskIds: [],
    };
    this.#videos.set(videoId, video);
    const add = (kind, rendition, chunk, rank, workMs, deps) => {
      const id = `${videoId}/${kind}${rendition ? `/${rendition}` : ''}${chunk >= 0 ? `/${chunk}` : ''}`;
      const t = {
        id, videoId, kind, rendition, chunk: Math.max(chunk, 0), rank, workMs: Math.round(workMs), cls, videoSeq: video.videoSeq,
        waiting: deps.length, dependents: [], state: 'blocked', attempts: 0, token: null, leaseUntil: 0, readySeq: 0,
      };
      this.#tasks.set(id, t);
      video.taskIds.push(id);
      for (const d of deps) this.#tasks.get(d).dependents.push(id);
      return id;
    };
    // Probe the source and find the cut points (keyframes, scene changes).
    const split = add('split', null, -1, 0, 1000 + durationMs * 0.01, []);
    const thumb = add('thumbnail', null, -1, 1, 2000, [split]);
    const stitches = [];
    renditions.forEach((r, i) => {
      const encodes = [];
      for (let c = 0; c < chunks; c++) {
        const len = Math.min(chunkLen, durationMs - c * chunkLen);
        encodes.push(add('encode', r, c, 2 + i, len * RENDITION_COST[r], [split]));
      }
      // One chunk needs no stitching: the encode output is the rendition.
      stitches.push(add('stitch', r, -1, 2 + i, chunks > 1 ? 500 + durationMs * 0.002 : 0, encodes));
    });
    add('metadata', null, -1, 0, 300, [...stitches, thumb]);
    this.#makeReady(this.#tasks.get(split));
    return { videoId, tasks: video.taskIds.length, chunks, class: cls };
  }

  #makeReady(t) {
    t.state = 'queued';
    t.readySeq = ++this.#seq;
    this.#queues.get(t.cls).push(t.id);
  }

  /** Moves due backoffs back to their queue and requeues tasks whose lease ran out. */
  poll() {
    const now = this.clock.now();
    while (this.#leases.size > 0 && this.#leases.peek().at <= now) {
      const { id, token } = this.#leases.pop();
      const t = this.#tasks.get(id);
      if (t.state !== 'running' || t.token !== token || t.leaseUntil > now) continue; // stale entry
      this.stats.leaseExpiries++;
      t.token = null; // fences the old worker
      this.#attemptFailed(t, now, false);
    }
    while (this.#delayed.size > 0 && this.#delayed.peek().at <= now) {
      const t = this.#tasks.get(this.#delayed.pop().id);
      if (t.state === 'delayed') this.#makeReady(t);
    }
  }

  /** @returns {number} tasks ready to run now */
  get runnable() {
    let n = 0;
    for (const q of this.#queues.values()) n += q.size;
    return n;
  }

  /** @returns {number|null} when the next backoff or lease deadline falls due */
  nextDeadline() {
    // Drop entries that no longer matter (completed tasks, extended leases).
    for (let top; (top = this.#leases.peek());) {
      const t = this.#tasks.get(top.id);
      if (t.state === 'running' && t.token === top.token && t.leaseUntil === top.at) break;
      this.#leases.pop();
    }
    while (this.#delayed.size > 0 && this.#tasks.get(this.#delayed.peek().id).state !== 'delayed') this.#delayed.pop();
    const a = this.#delayed.peek()?.at ?? Infinity;
    const b = this.#leases.peek()?.at ?? Infinity;
    const m = Math.min(a, b);
    return m === Infinity ? null : m;
  }

  #pickClass() {
    let best = null;
    let total = 0;
    for (const [cls, q] of this.#queues) {
      if (q.size === 0) continue;
      const w = this.priorities ? this.weights[cls] : 1;
      total += w;
      this.#current.set(cls, this.#current.get(cls) + w);
      if (best === null || this.#current.get(cls) > this.#current.get(best)) best = cls;
    }
    if (best !== null) this.#current.set(best, this.#current.get(best) - total);
    return best;
  }

  /**
   * A worker asks for work.
   * @param {string} workerId
   * @returns {{taskId: string, token: number, kind: string, videoId: string, rendition: string|null, chunk: number, workMs: number, attempt: number, leaseUntil: number}|null}
   */
  claim(workerId) {
    this.poll();
    const now = this.clock.now();
    for (;;) {
      const cls = this.#pickClass();
      if (cls === null) return null;
      const t = this.#tasks.get(this.#queues.get(cls).pop());
      if (t.state !== 'queued') continue; // skipped after its rendition or video failed
      t.state = 'running';
      t.attempts++;
      t.token = ++this.#tokens;
      t.workerId = workerId;
      t.leaseUntil = now + this.leaseMs;
      this.#leases.push({ at: t.leaseUntil, id: t.id, token: t.token });
      this.stats.claims++;
      return { taskId: t.id, token: t.token, kind: t.kind, videoId: t.videoId, rendition: t.rendition, chunk: t.chunk, workMs: t.workMs, attempt: t.attempts, leaseUntil: t.leaseUntil };
    }
  }

  #live(taskId, token) {
    const t = this.#tasks.get(taskId);
    if (!t) throw new VideoError(404, `unknown task ${taskId}`);
    this.poll();
    return t.state === 'running' && t.token === token ? t : null;
  }

  /**
   * Extends the lease of a running task.
   * @returns {boolean} false: the lease is gone, stop working on it
   */
  heartbeat(taskId, token) {
    const t = this.#live(taskId, token);
    if (!t) return false;
    t.leaseUntil = this.clock.now() + this.leaseMs;
    this.#leases.push({ at: t.leaseUntil, id: t.id, token });
    this.stats.heartbeats++;
    return true;
  }

  /**
   * A worker reports success.
   * @returns {{accepted: boolean}} false when the token is stale (fenced)
   */
  complete(taskId, token) {
    const t = this.#live(taskId, token);
    if (!t) {
      this.stats.staleRejected++;
      return { accepted: false };
    }
    t.state = 'done';
    t.token = null;
    this.stats.completed++;
    this.#resolved(t, this.clock.now());
    return { accepted: true };
  }

  /**
   * A worker reports a failed attempt (encoder error, bad input).
   * @returns {{accepted: boolean, retryAt: number|null}}
   */
  fail(taskId, token) {
    const t = this.#live(taskId, token);
    if (!t) {
      this.stats.staleRejected++;
      return { accepted: false, retryAt: null };
    }
    this.stats.failedAttempts++;
    t.token = null;
    return { accepted: true, retryAt: this.#attemptFailed(t, this.clock.now(), true) };
  }

  /** Retry (with backoff after an error, at once after a lost lease) or give up. */
  #attemptFailed(t, now, withBackoff) {
    if (t.attempts < this.maxAttempts) {
      this.stats.retries++;
      if (!withBackoff) {
        this.#makeReady(t);
        return now;
      }
      t.state = 'delayed';
      const at = now + backoffMs(t.attempts, this.backoff, this.rand);
      this.#delayed.push({ at, id: t.id });
      return at;
    }
    t.state = 'failed';
    this.stats.failedTasks++;
    const v = this.#videos.get(t.videoId);
    if (t.kind === 'encode' || t.kind === 'stitch') {
      // The rendition is dropped: skip its other chunks, resolve its stitch.
      v.renditions.set(t.rendition, 'failed');
      this.onEvent({ type: 'rendition_failed', videoId: t.videoId, rendition: t.rendition, at: now });
      let stitch = null;
      for (const id of v.taskIds) {
        const o = this.#tasks.get(id);
        if (o.rendition !== t.rendition || o === t) continue;
        if (o.kind === 'stitch') stitch = o;
        else if (o.state === 'queued' || o.state === 'delayed' || o.state === 'blocked') o.state = 'skipped';
      }
      // Resolve the stitch once, even if a second chunk of the rendition fails later.
      if (t.kind === 'encode' && stitch.state === 'blocked') {
        stitch.state = 'skipped';
        this.#resolved(stitch, now);
      } else if (t.kind === 'stitch') this.#resolved(t, now);
    } else if (t.kind === 'thumbnail') {
      this.#resolved(t, now); // not fatal: the player shows the first frame
    } else this.#failVideo(v, now);
    return null;
  }

  #failVideo(v, now) {
    if (v.status !== 'processing') return;
    v.status = 'failed';
    v.failedAt = now;
    for (const id of v.taskIds) {
      const o = this.#tasks.get(id);
      if (o.state === 'queued' || o.state === 'delayed' || o.state === 'blocked') o.state = 'skipped';
    }
    this.onEvent({ type: 'failed', videoId: v.videoId, at: now });
  }

  /** A task is finished (done, or skipped/failed in a way the DAG tolerates). */
  #resolved(t, now) {
    const v = this.#videos.get(t.videoId);
    if (v.status !== 'processing') return;
    if (t.kind === 'stitch' && t.state === 'done') {
      v.renditions.set(t.rendition, 'done');
      this.onEvent({ type: 'rendition_ready', videoId: v.videoId, rendition: t.rendition, at: now });
      if (v.firstPlayableAt === null) {
        v.firstPlayableAt = now;
        this.onEvent({ type: 'playable', videoId: v.videoId, at: now });
      }
    }
    if (t.kind === 'metadata') {
      v.status = 'ready';
      v.readyAt = now;
      this.onEvent({ type: 'ready', videoId: v.videoId, at: now });
      return;
    }
    for (const id of t.dependents) {
      const d = this.#tasks.get(id);
      if (d.state !== 'blocked') continue;
      if (--d.waiting > 0) continue;
      if (d.kind === 'metadata' && ![...v.renditions.values()].includes('done')) {
        this.#failVideo(v, now); // every rendition failed
        return;
      }
      if (d.workMs === 0) {
        // Nothing to do (a single chunk needs no stitch): resolve at once.
        d.state = 'done';
        this.#resolved(d, now);
      } else this.#makeReady(d);
    }
  }

  /**
   * @param {string} videoId
   * @returns {{videoId: string, status: string, class: string, submittedAt: number, firstPlayableAt: number|null, readyAt: number|null, failedAt: number|null, renditions: Record<string, string>}}
   * @throws {VideoError} 404
   */
  video(videoId) {
    const v = this.#videos.get(videoId);
    if (!v) throw new VideoError(404, 'video not found');
    return {
      videoId, status: v.status, class: v.cls, submittedAt: v.submittedAt, firstPlayableAt: v.firstPlayableAt, readyAt: v.readyAt,
      failedAt: v.failedAt, renditions: Object.fromEntries(v.renditions),
    };
  }

  /** @returns {string[]} ids of every submitted video, in submit order */
  videoIds() {
    return [...this.#videos.keys()];
  }

  /**
   * @param {string} videoId
   * @returns {{id: string, kind: string, state: string, attempts: number}[]} the DAG's tasks
   */
  tasksOf(videoId) {
    const v = this.#videos.get(videoId);
    if (!v) throw new VideoError(404, 'video not found');
    return v.taskIds.map((id) => {
      const t = this.#tasks.get(id);
      return { id, kind: t.kind, rendition: t.rendition, chunk: t.chunk, state: t.state, attempts: t.attempts, workMs: t.workMs };
    });
  }
}
