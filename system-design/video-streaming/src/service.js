/**
 * The streaming service (a YouTube style system) over node:http.
 *
 *   POST  /videos                                  {title, width, height, durationMs, channel?, category?} -> 202
 *   POST  /uploads                                 resumable upload: {sizeBytes, title, width, height, durationMs, ...} -> 201
 *   HEAD  /uploads/:id                             Upload-Offset: what the server has (resume from there)
 *   PATCH /uploads/:id                             Upload-Offset + chunk -> 204, or 201 + the video when complete
 *   GET   /videos/:id                              status, publish state, views (?consistency=strong: exact count)
 *   GET   /videos/:id/master.m3u8                  HLS master playlist
 *   GET   /videos/:id/:rendition/index.m3u8        HLS media playlist
 *   GET   /videos/:id/:rendition/segment-:n.ts     a segment, through the CDN; honours Range (206 / 416)
 *   HEAD  the same segment URL                     headers only
 *   POST  /videos/:id/views                        {userId, watchMs, eventId?} -> 202 {counted, reason}
 *   GET   /videos/:id/next?user=u1                 up next
 *   GET   /feed?user=u1                            home feed
 *   PUT   /users/:user/subscriptions/:channel      subscribe -> 204
 *   POST  /videos/:id/takedown                     X-Admin-Token required (only when an admin token is set);
 *                                                  also blocks new uploads of the same file
 *   POST  /videos/:id/reinstate                    the same, undoes a takedown and unblocks the file
 *   GET   /cdn/stats                               hit ratios per tier, origin requests
 *   GET   /metrics                                 Prometheus text format
 *   GET   /health
 *
 * The viewer's edge PoP is chosen by the `X-Edge-Pop` header (default: the
 * first PoP); in production DNS or anycast routes a viewer to a nearby PoP.
 * Every response carries `X-Request-Id` (the caller's when well formed) and
 * every request writes one JSON log line with it.
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { CdnNetwork, Origin } from './cdn.js';
import { systemClock } from './clock.js';
import { VideoError, counterIds } from './errors.js';
import { Catalog, FeedService } from './feed.js';
import { masterPlaylist, mediaPlaylist } from './hls.js';
import { requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE, Registry } from './metrics.js';
import { TranscodePipeline, validateUpload } from './pipeline.js';
import { PublishStateMachine } from './publish.js';
import { contentRange, parseRange } from './range.js';
import { segmentBytes } from './segmenter.js';
import { UploadStore, parseChecksum } from './upload.js';
import { ViewCounter } from './views.js';

/** Largest accepted JSON body (upload metadata only). */
export const MAX_BODY_BYTES = 8 * 1024;
/** Largest chunk of a resumable upload in one PATCH. */
export const MAX_CHUNK_BYTES = 8 * 2 ** 20;
/** Default edge PoPs. */
export const DEFAULT_POPS = Object.freeze(['pop-1', 'pop-2']);

const NAME = /^[a-z0-9][a-z0-9-]{0,63}$/;
const ID = /^[A-Za-z0-9._:-]{1,64}$/;

/** Pipeline + origin + CDN + uploads + views + feed, independent of HTTP so it can be tested without sockets. */
export class VideoService {
  /**
   * @param {object} [options]
   * @param {TranscodePipeline} [options.pipeline]
   * @param {string[]} [options.pops]
   * @param {number} [options.edgeCapacityBytes=64 MiB] per edge
   * @param {number} [options.shieldCapacityBytes=256 MiB] 0 disables the shield
   * @param {boolean} [options.autoTranscode=true] run the queue right after an upload
   *   (stands in for workers that pick jobs up within seconds)
   * @param {Registry} [options.metrics]
   * @param {object} [options.logger]
   * @param {UploadStore} [options.uploads]
   * @param {ViewCounter} [options.views]
   * @param {string[]} [options.blockedFingerprints] SHA-256 (hex) of content that was taken down
   *   before this process started; every takedown adds to the list, a reinstatement removes from it
   * @param {string|null} [options.adminToken] enables POST /videos/:id/takedown and /reinstate
   * @param {number} [options.feedBudgetMs]
   * @param {(source: string, userId: string) => number} [options.feedLatency]
   */
  constructor({
    pipeline = new TranscodePipeline(), pops = DEFAULT_POPS, edgeCapacityBytes = 64 * 2 ** 20, shieldCapacityBytes = 256 * 2 ** 20, autoTranscode = true,
    metrics = new Registry(), logger = silentLogger, uploads, views, blockedFingerprints = [], adminToken = null, feedBudgetMs, feedLatency,
  } = {}) {
    this.pipeline = pipeline;
    this.autoTranscode = autoTranscode;
    this.clock = pipeline.clock ?? systemClock;
    // The origin builds segment bytes on demand from the pipeline's
    // metadata; a real origin reads them from object storage.
    this.origin = new Origin((key) => {
      const [id, name, index] = key.split('/');
      const seg = this.pipeline.rendition(id, name)?.segments[Number(index)];
      return seg ? segmentBytes(id, name, seg.index, seg.bytes) : null;
    });
    this.cdn = new CdnNetwork({ origin: this.origin, pops, edgeCapacityBytes, shieldCapacityBytes });
    this.pops = [...pops];
    this.metrics = metrics;
    this.logger = logger;
    this.adminToken = adminToken;
    // In production both are tables: the block list keyed by fingerprint, and the fingerprint a column of the video.
    this.blocked = new Set(blockedFingerprints);
    this.fingerprints = new Map(); // video id -> SHA-256 of its file
    this.uploads = uploads ?? new UploadStore({ clock: this.clock });
    this.views = views ?? new ViewCounter({ clock: this.clock });
    this.catalog = new Catalog();
    this.eventIds = counterIds('ev-');
    const m = {
      transitions: metrics.counter('publish_transitions_total', 'Publishing state machine transitions, by target state.'),
      views: metrics.counter('video_views_total', 'View reports by outcome (counted, repeat, duplicate_event, too_short).'),
      uploadChunks: metrics.counter('upload_chunks_total', 'Resumable upload chunks by result.'),
      uploadBytes: metrics.counter('upload_bytes_total', 'Bytes received by resumable uploads.'),
      uploads: metrics.counter('uploads_total', 'Upload sessions by event (created, completed).'),
    };
    this.m = m;
    this.publish = new PublishStateMachine({ clock: this.clock, onTransition: (_id, _from, to) => m.transitions.inc({ to }) });
    this.feed = new FeedService({
      catalog: this.catalog, clock: this.clock, budgetMs: feedBudgetMs, latency: feedLatency,
      views: (id) => this.views.count(id).views,
      visible: (id) => this.publish.has(id) && this.publish.get(id).state === 'ready',
    });
    this.#collectors();
  }

  #collectors() {
    const reg = this.metrics;
    const cdnReq = reg.counter('cdn_requests_total', 'Segment requests answered, by the tier that served them.');
    const originBytes = reg.counter('cdn_origin_bytes_total', 'Bytes read from the origin.');
    const hitRatio = reg.gauge('cdn_hit_ratio', 'Hit ratio of each CDN tier.');
    const pending = reg.gauge('transcode_jobs_pending', 'Transcode jobs waiting.');
    const viewsPending = reg.gauge('view_counter_pending_views', 'Views counted but not yet aggregated into the displayed count.');
    const lag = reg.gauge('view_count_lag_seconds', 'Age of the oldest view not yet visible on the page.');
    const feedReq = reg.counter('feed_requests_total', 'Feed and up-next requests, by result.');
    const blocked = reg.gauge('blocked_fingerprints', 'Files that may not be uploaded, because a video made from them was taken down.');
    const sessions = reg.gauge('upload_sessions', 'Upload sessions held (open and completed).');
    reg.onCollect(() => {
      const s = this.cdn.stats();
      let edgeHits = 0;
      let edgeTotal = 0;
      for (const e of Object.values(s.edges)) {
        edgeHits += e.hits;
        edgeTotal += e.hits + e.misses;
      }
      cdnReq.sync({ tier: 'edge' }, edgeHits);
      cdnReq.sync({ tier: 'shield' }, s.shield ? s.shield.hits : 0);
      cdnReq.sync({ tier: 'origin' }, s.origin.requests);
      originBytes.sync({}, s.origin.bytesServed);
      hitRatio.set({ tier: 'edge' }, edgeTotal === 0 ? 0 : edgeHits / edgeTotal);
      if (s.shield) hitRatio.set({ tier: 'shield' }, s.shield.hitRatio);
      pending.set({}, this.pipeline.pending);
      viewsPending.set({}, this.views.pendingViews());
      lag.set({}, this.views.oldestPendingMs() / 1000);
      const f = this.feed.stats;
      feedReq.sync({ result: 'full' }, f.requests - f.degraded);
      feedReq.sync({ result: 'degraded' }, f.degraded);
      sessions.set({}, this.uploads.size);
      blocked.set({}, this.blocked.size);
    });
  }

  /** Records a new video in the catalogue and the state machine, then starts (or blocks) it. */
  #register(id, input, fingerprint) {
    const channel = input.channel ?? 'default';
    const category = input.category ?? 'general';
    this.catalog.add({ videoId: id, title: input.title.trim(), channel, category, publishedAt: this.clock.now() });
    this.publish.create(id);
    if (fingerprint !== null) this.fingerprints.set(id, fingerprint);
    if (fingerprint !== null && this.blocked.has(fingerprint)) {
      // A re-upload of removed content: never transcoded, never served.
      this.pipeline.cancel(id);
      this.publish.apply(id, { event: 'policy_blocked', stepId: `policy:${id}` });
      return this.status(id);
    }
    this.publish.apply(id, { event: 'transcode_started', stepId: `start:${id}` });
    if (this.autoTranscode) this.pipeline.runUntilIdle();
    return this.status(id);
  }

  #checkNames(input) {
    for (const k of ['channel', 'category']) {
      if (input[k] !== undefined && (typeof input[k] !== 'string' || !NAME.test(input[k]))) throw new VideoError(400, `${k} must be lowercase letters, digits and dashes`);
    }
  }

  /**
   * @param {object} input upload metadata
   * @returns {object} the video's status
   */
  upload(input) {
    this.#checkNames(input ?? {});
    const { id } = this.pipeline.upload(input);
    return this.#register(id, input, null);
  }

  /**
   * Opens a resumable upload session; the metadata is checked now, before any byte is sent.
   * @param {{sizeBytes: number, title: string, width: number, height: number, durationMs: number, channel?: string, category?: string}} input
   * @returns {{id: string, offset: number, length: number, expiresAt: number}}
   */
  createUpload(input) {
    const { sizeBytes, title, width, height, durationMs, channel, category } = input;
    this.#checkNames(input);
    validateUpload({ title, width, height, durationMs });
    const session = this.uploads.create({ sizeBytes, metadata: { title, width, height, durationMs, channel, category } });
    this.m.uploads.inc({ event: 'created' });
    return session;
  }

  /**
   * Appends one chunk; the last one creates the video (exactly once).
   * @param {string} uploadId
   * @param {number} offset
   * @param {Buffer} chunk
   * @param {string|null} [checksum]
   * @returns {{offset: number, complete: boolean, video: object|null}}
   */
  appendUpload(uploadId, offset, chunk, checksum = null) {
    let r;
    try {
      r = this.uploads.append(uploadId, offset, chunk, checksum);
    } catch (err) {
      if (err instanceof VideoError) this.m.uploadChunks.inc({ result: err.status === 409 ? 'conflict' : err.status === 460 ? 'checksum_mismatch' : 'rejected' });
      throw err;
    }
    this.m.uploadChunks.inc({ result: r.duplicate ? 'duplicate' : 'appended' });
    if (!r.duplicate) this.m.uploadBytes.inc({}, chunk.length);
    if (!r.complete) return { offset: r.offset, complete: false, video: null };
    if (r.videoId) return { offset: r.offset, complete: true, video: this.status(r.videoId) }; // retried last chunk
    const { id } = this.pipeline.upload(r.metadata);
    this.uploads.bind(uploadId, id);
    this.m.uploads.inc({ event: 'completed' });
    return { offset: r.offset, complete: true, video: this.#register(id, r.metadata, r.fingerprint) };
  }

  /** Moves the publish state forward from what the pipeline finished (idempotent steps). */
  #reconcile(id, base) {
    // The version makes the step id new for every run: a video that was blocked and resumed can finish a second time.
    const { state, version } = this.publish.get(id);
    if (state === 'processing' && base.status === 'ready') this.publish.apply(id, { event: 'transcode_finished', stepId: `finished:${id}:${version}` });
    else if (state === 'processing' && base.status === 'failed') this.publish.apply(id, { event: 'transcode_failed', stepId: `failed:${id}:${version}` });
  }

  /**
   * @param {string} id
   * @param {{strong?: boolean}} [options] strong: exact view count (reads every sub-counter)
   * @returns {object} status
   */
  status(id, { strong = false } = {}) {
    const base = this.pipeline.status(id);
    if (!this.publish.has(id)) {
      // A video queued straight into the pipeline (tests do this).
      this.publish.create(id);
      this.publish.apply(id, { event: 'transcode_started', stepId: `start:${id}` });
    }
    this.#reconcile(id, base);
    const publishState = this.publish.get(id).state;
    const meta = this.catalog.get(id);
    const v = strong ? this.views.exactCount(id) : this.views.count(id);
    const blocked = publishState === 'blocked';
    return {
      ...base,
      status: blocked ? 'blocked' : base.status,
      playable: !blocked && base.playable,
      publishState,
      channel: meta?.channel ?? 'default',
      category: meta?.category ?? 'general',
      views: v.views,
      watchTimeMs: v.watchMs,
      viewsConsistency: strong ? 'strong' : 'eventual',
    };
  }

  #servable(id) {
    this.pipeline.status(id); // 404 for an unknown video
    if (this.publish.has(id) && this.publish.get(id).state === 'blocked') throw new VideoError(451, 'video unavailable');
  }

  /**
   * @param {string} id
   * @returns {string} the master playlist
   * @throws {VideoError} 404 if unknown or not playable yet, 451 if blocked
   */
  master(id) {
    this.#servable(id);
    return masterPlaylist(this.pipeline.renditions(id));
  }

  /**
   * @param {string} id
   * @param {string} name rendition
   * @returns {string} the media playlist
   * @throws {VideoError} 404, 451
   */
  media(id, name) {
    const r = this.#rendition(id, name);
    return mediaPlaylist(r.segments);
  }

  #rendition(id, name) {
    this.#servable(id);
    const r = this.pipeline.rendition(id, name);
    if (!r) throw new VideoError(404, `rendition "${name}" is not available`);
    return r;
  }

  /**
   * A segment through the CDN.
   * @param {string} id
   * @param {string} name
   * @param {number} index
   * @param {string} [pop]
   * @returns {{body: Buffer, servedBy: string}}
   * @throws {VideoError} 404 for a missing segment, 400 for an unknown PoP, 451 if blocked
   */
  segment(id, name, index, pop = this.pops[0]) {
    this.#rendition(id, name);
    const hit = this.cdn.get(`${id}/${name}/${index}`, pop);
    if (!hit) throw new VideoError(404, 'segment not found');
    return hit;
  }

  /**
   * A play report from a player.
   * @param {string} id
   * @param {{userId?: unknown, watchMs?: unknown, eventId?: unknown}} input
   * @returns {{counted: boolean, reason: string, eventId: string}}
   */
  recordView(id, { userId, watchMs, eventId } = {}) {
    const s = this.status(id);
    if (s.publishState === 'blocked') throw new VideoError(451, 'video unavailable');
    if (!s.playable) throw new VideoError(409, 'video is not playable yet');
    if (typeof userId !== 'string' || !ID.test(userId)) throw new VideoError(400, 'userId must be 1-64 characters [A-Za-z0-9._:-]');
    if (!Number.isInteger(watchMs) || watchMs < 0 || watchMs > s.source.durationMs * 4) throw new VideoError(400, 'watchMs must be a non-negative integer, at most 4x the duration');
    if (eventId !== undefined && (typeof eventId !== 'string' || !ID.test(eventId))) throw new VideoError(400, 'eventId must be 1-64 characters [A-Za-z0-9._:-]');
    // Without a client event id a retried report cannot be recognised; players should send one.
    const ev = eventId ?? this.eventIds();
    const r = this.views.record({ eventId: ev, videoId: id, userId, watchMs, durationMs: s.source.durationMs });
    this.m.views.inc({ result: r.reason });
    this.feed.watched(userId, id);
    return { ...r, eventId: ev };
  }

  /** The periodic aggregation job (a timer in src/index.js, called directly by tests). */
  aggregateViews() {
    return this.views.aggregate();
  }

  #requireAdmin(token) {
    if (!this.adminToken) throw new VideoError(404, 'not found');
    if (token !== this.adminToken) throw new VideoError(403, 'admin token required');
  }

  /** A video's status for a moderator: may its file come in again, and which other live videos hold the same file? */
  #moderationView(id) {
    const fp = this.fingerprints.get(id);
    const copies = [];
    if (fp !== undefined) {
      for (const [other, f] of this.fingerprints) if (other !== id && f === fp && this.publish.get(other).state !== 'blocked') copies.push(other);
    }
    return { ...this.status(id), contentBlocked: fp !== undefined && this.blocked.has(fp), liveCopies: copies };
  }

  /**
   * Takes a video down (moderation) and remembers its fingerprint, so that
   * the same file is blocked when it is uploaded again. Copies that are
   * already live are listed, not blocked: one of them may be the original.
   * A video made with POST /videos has no file here, so no fingerprint.
   * @param {string} id
   * @param {string|undefined} token
   * @returns {object} status, `contentBlocked` and `liveCopies`
   */
  takedown(id, token) {
    this.#requireAdmin(token);
    const { publishState } = this.status(id); // 404 for an unknown video, and reconcile first
    const fp = this.fingerprints.get(id);
    // The file first: an upload that finishes between the two steps must not get through.
    if (fp !== undefined) this.blocked.add(fp);
    if (publishState !== 'blocked') { // already down: idempotent
      // A published video is taken down; one still processing is blocked before it ever goes live.
      const event = publishState === 'ready' ? 'takedown' : 'policy_blocked';
      // One step id per version: with one per video, a second takedown after an appeal would look like a redelivery.
      this.publish.apply(id, { event, stepId: `takedown:${id}:${this.publish.get(id).version}` });
    }
    return this.#moderationView(id);
  }

  /**
   * Undoes a takedown (an appeal was granted, or it was a mistake): the file
   * may be uploaded again, and the video goes live, or back to processing if
   * its transcode was never finished. Other videos that were blocked for the
   * same file stay blocked until they are reinstated themselves.
   * @param {string} id
   * @param {string|undefined} token
   * @returns {object} status, `contentBlocked` and `liveCopies`
   */
  reinstate(id, token) {
    this.#requireAdmin(token);
    const { publishState } = this.status(id);
    if (publishState === 'blocked') { // otherwise there is nothing to undo: idempotent
      this.blocked.delete(this.fingerprints.get(id));
      this.pipeline.resume(id);
      const done = this.pipeline.status(id).status === 'ready';
      this.publish.apply(id, { event: done ? 'reinstate' : 'retry', stepId: `reinstate:${id}:${this.publish.get(id).version}` });
      if (!done && this.autoTranscode) this.pipeline.runUntilIdle();
    }
    return this.#moderationView(id);
  }
}

async function readBody(req, max) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > max) throw new VideoError(413, 'request body too large');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readJson(req) {
  const type = req.headers['content-type'] ?? '';
  if (!type.startsWith('application/json')) throw new VideoError(415, 'Content-Type must be application/json');
  const raw = await readBody(req, MAX_BODY_BYTES);
  let body;
  try {
    body = JSON.parse(raw.toString('utf8'));
  } catch {
    throw new VideoError(400, 'body is not valid JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new VideoError(400, 'body must be a JSON object');
  return body;
}

function sendJson(res, status, value, headers = {}) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body), ...headers });
  res.end(body);
}

function sendText(res, req, status, type, text, cacheControl) {
  res.writeHead(status, { 'Content-Type': type, 'Content-Length': Buffer.byteLength(text), 'Cache-Control': cacheControl });
  res.end(req.method === 'HEAD' ? undefined : text);
}

/**
 * Writes a segment, whole (200) or partial (206), or 416.
 * @param {http.IncomingMessage} req
 * @param {http.ServerResponse} res
 * @param {{body: Buffer, servedBy: string}} hit
 * @param {string} etag
 * @returns {number} the status sent
 */
function sendSegment(req, res, hit, etag) {
  const size = hit.body.length;
  const headers = {
    'Content-Type': 'video/mp2t',
    'Accept-Ranges': 'bytes',
    // Segments never change (a re-encode gets new URLs), so caches may keep them for a year.
    'Cache-Control': 'public, max-age=31536000, immutable',
    ETag: etag,
    'X-Cache': hit.servedBy === 'edge' ? 'HIT' : 'MISS',
    'X-Served-By': hit.servedBy,
  };
  const range = parseRange(req.headers.range, size);
  if (range?.unsatisfiable) {
    res.writeHead(416, { ...headers, 'Content-Range': contentRange(null, size), 'Content-Length': 0 });
    res.end();
    return 416;
  }
  if (range) {
    const length = range.end - range.start + 1;
    res.writeHead(206, { ...headers, 'Content-Range': contentRange(range, size), 'Content-Length': length });
    res.end(req.method === 'HEAD' ? undefined : hit.body.subarray(range.start, range.end + 1));
    return 206;
  }
  res.writeHead(200, { ...headers, 'Content-Length': size });
  res.end(req.method === 'HEAD' ? undefined : hit.body);
  return 200;
}

/**
 * Route name for metrics labels: a fixed set, never the raw path (one time
 * series per video id would overload Prometheus).
 * @param {string} method
 * @param {string[]} parts path segments
 * @returns {string}
 */
export function routeOf(method, parts) {
  const [a, , c, d] = parts;
  if (parts.length === 1) return { health: 'health', metrics: 'metrics', feed: 'feed', videos: 'video_create', uploads: 'upload_create' }[a] ?? 'other';
  if (a === 'cdn') return 'cdn_stats';
  if (a === 'uploads' && parts.length === 2) return method === 'PATCH' ? 'upload_patch' : 'upload_head';
  if (a === 'users') return 'subscribe';
  if (a !== 'videos') return 'other';
  if (parts.length === 2) return 'video_status';
  if (parts.length === 3) return { 'master.m3u8': 'master', views: 'views', next: 'next', takedown: 'takedown', reinstate: 'reinstate' }[c] ?? 'other';
  if (parts.length === 4) return d === 'index.m3u8' ? 'media' : 'segment';
  return 'other';
}

/**
 * Builds the request handler for a VideoService.
 * @param {VideoService} app
 * @param {{requestIds?: () => string}} [options] request id source (default: random UUIDs)
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(app, { requestIds } = {}) {
  const metrics = app.metrics ?? new Registry();
  const requests = metrics.counter('http_requests_total', 'HTTP requests by route and status.');
  const duration = metrics.histogram('http_request_duration_seconds', 'HTTP request latency by route.');
  const logger = app.logger ?? silentLogger;
  return async (req, res) => {
    const started = performance.now();
    const requestId = requestIdFrom(req.headers['x-request-id'], requestIds);
    res.setHeader('X-Request-Id', requestId);
    let route = 'other';
    let status = 500;
    const reply = (code, value, headers) => {
      status = code;
      sendJson(res, code, value, headers);
    };
    const empty = (code, headers = {}) => {
      status = code;
      res.writeHead(code, headers);
      res.end();
    };
    try {
      if (!URL.canParse(req.url, 'http://placeholder')) throw new VideoError(400, 'bad request target');
      const url = new URL(req.url, 'http://placeholder');
      const { pathname } = url;
      const parts = pathname.split('/').filter(Boolean).map(decodeURIComponent);
      route = routeOf(req.method, parts);
      const read = req.method === 'GET' || req.method === 'HEAD';
      if (pathname === '/health' && read) return reply(200, { status: 'ok', pendingJobs: app.pipeline.pending });
      if (pathname === '/metrics' && read) {
        status = 200;
        return sendText(res, req, 200, PROMETHEUS_CONTENT_TYPE, metrics.render(), 'no-store');
      }
      if (pathname === '/cdn/stats' && read) return reply(200, app.cdn.stats());
      if (pathname === '/feed') {
        if (!read) throw new VideoError(405, 'use GET');
        return reply(200, app.feed.home(url.searchParams.get('user') ?? '', { category: url.searchParams.get('category') }));
      }
      if (pathname === '/videos') {
        if (req.method !== 'POST') throw new VideoError(405, 'use POST');
        const s = app.upload(await readJson(req));
        // 202: accepted, the transcode may still be running.
        return reply(202, s, { Location: `/videos/${s.id}` });
      }
      if (pathname === '/uploads') {
        if (req.method !== 'POST') throw new VideoError(405, 'use POST');
        const u = app.createUpload(await readJson(req));
        return reply(201, u, { Location: `/uploads/${u.id}`, 'Upload-Offset': u.offset, 'Upload-Length': u.length });
      }
      if (parts[0] === 'uploads' && parts.length === 2) {
        const id = parts[1];
        if (read) {
          const h = app.uploads.head(id);
          // The offset changes with every chunk, so it must never be cached.
          const headers = { 'Upload-Offset': h.offset, 'Upload-Length': h.length, 'Cache-Control': 'no-store' };
          return req.method === 'HEAD' ? empty(200, headers) : reply(200, h, headers);
        }
        if (req.method !== 'PATCH') throw new VideoError(405, 'use HEAD, GET or PATCH');
        if (req.headers['content-type'] !== 'application/offset+octet-stream') throw new VideoError(415, 'Content-Type must be application/offset+octet-stream');
        const offsetHeader = req.headers['upload-offset'];
        if (!/^\d{1,15}$/.test(offsetHeader ?? '')) throw new VideoError(400, 'Upload-Offset header must be a non-negative integer');
        const checksum = parseChecksum(req.headers['upload-checksum']);
        const chunk = await readBody(req, MAX_CHUNK_BYTES);
        const r = app.appendUpload(id, Number(offsetHeader), chunk, checksum);
        if (r.complete) return reply(201, r.video, { Location: `/videos/${r.video.id}`, 'Upload-Offset': r.offset });
        return empty(204, { 'Upload-Offset': r.offset });
      }
      if (parts[0] === 'users' && parts.length === 4 && parts[2] === 'subscriptions') {
        if (req.method !== 'PUT') throw new VideoError(405, 'use PUT');
        app.feed.subscribe(parts[1], parts[3]);
        return empty(204);
      }
      if (parts[0] === 'videos' && parts.length >= 2) {
        const id = parts[1];
        if (parts.length === 3 && parts[2] === 'views') {
          if (req.method !== 'POST') throw new VideoError(405, 'use POST');
          return reply(202, app.recordView(id, await readJson(req)));
        }
        if (parts.length === 3 && (parts[2] === 'takedown' || parts[2] === 'reinstate')) {
          if (req.method !== 'POST') throw new VideoError(405, 'use POST');
          return reply(200, app[parts[2]](id, req.headers['x-admin-token']));
        }
        if (!read) throw new VideoError(405, 'use GET or HEAD');
        if (parts.length === 2) return reply(200, app.status(id, { strong: url.searchParams.get('consistency') === 'strong' }));
        if (parts.length === 3 && parts[2] === 'next') return reply(200, app.feed.upNext(id, url.searchParams.get('user') ?? 'anonymous'));
        if (parts.length === 3 && parts[2] === 'master.m3u8') {
          const text = app.master(id);
          const ready = app.status(id).status === 'ready';
          status = 200;
          // While renditions are still being added the master changes, so it must not be cached for long.
          return sendText(res, req, 200, 'application/vnd.apple.mpegurl', text, ready ? 'public, max-age=3600' : 'no-cache');
        }
        if (parts.length === 4 && parts[3] === 'index.m3u8') {
          status = 200;
          return sendText(res, req, 200, 'application/vnd.apple.mpegurl', app.media(id, parts[2]), 'public, max-age=3600');
        }
        const seg = parts.length === 4 ? /^segment-(\d{1,6})\.ts$/.exec(parts[3]) : null;
        if (seg) {
          const index = Number(seg[1]);
          const pop = req.headers['x-edge-pop'] ?? app.pops[0];
          const hit = app.segment(id, parts[2], index, pop);
          status = sendSegment(req, res, hit, `"${id}-${parts[2]}-${index}-${hit.body.length}"`);
          return undefined;
        }
      }
      throw new VideoError(404, 'not found');
    } catch (err) {
      if (err instanceof VideoError) {
        const conflict = err.offset !== undefined;
        return reply(err.status, conflict ? { error: err.message, offset: err.offset } : { error: err.message }, conflict ? { 'Upload-Offset': err.offset } : {});
      }
      if (err instanceof URIError) return reply(400, { error: 'malformed path' });
      logger.error('unhandled error', { requestId, error: String(err?.stack ?? err) });
      return reply(500, { error: 'internal error' });
    } finally {
      const seconds = (performance.now() - started) / 1000;
      requests.inc({ route, status: String(status) });
      duration.observe({ route }, seconds);
      logger.info('request', { requestId, method: req.method, route, status, ms: Math.round(seconds * 1e5) / 100 });
    }
  };
}

/**
 * Creates (but does not start) an http.Server for the app.
 * @param {VideoService} app
 * @param {{requestIds?: () => string}} [options]
 * @returns {http.Server}
 */
export function createServer(app, options) {
  return http.createServer(createHandler(app, options));
}
