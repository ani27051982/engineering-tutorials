/**
 * Example 1: upload -> transcoding pipeline with a renditions ladder.
 *
 * Viewers have very different screens and connections, so one upload is
 * transcoded into several *renditions* (the "ladder"): the same video at
 * several resolutions and bitrates. The player later picks a rung per
 * segment (see abr.js).
 *
 * Rules the planner follows:
 *   - never upscale: a 720p upload gets 240p..720p, not a blurry 1080p;
 *   - keep the source's aspect ratio, rounding widths to even numbers
 *     (H.264 with 4:2:0 chroma needs even dimensions);
 *   - reject sources below the lowest rung.
 *
 * The pipeline is a job queue, one job per (video, rendition). Jobs for the
 * lowest rungs run first, so a video becomes *playable* (at low quality)
 * long before the 1080p encode finishes: that is the order in which large
 * platforms make a fresh upload watchable. A failed job is retried up to
 * `maxAttempts` times; a rung that still fails is dropped and the video is
 * served without it rather than not at all.
 *
 * Encoding itself is simulated (segmenter.js); everything is synchronous
 * and driven by `runNext()`, so tests control exactly when work happens.
 * Production runs the same queue on many worker machines (each job may
 * itself be split into time ranges encoded in parallel).
 * @module pipeline
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { VideoError, counterIds } from './errors.js';
import { DEFAULT_GOP_MS, DEFAULT_SEGMENT_MS, encodeSegments, segmentTimeline } from './segmenter.js';

/** Audio bitrate added to every rendition (one stereo AAC track). */
export const AUDIO_KBPS = 128;

/**
 * The renditions ladder, lowest first. Bitrates are typical H.264 values for
 * each resolution; real services tune them per title ("per-title
 * encoding") because a cartoon needs far fewer bits than a football match.
 * `codecs` is the RFC 6381 string the HLS master playlist advertises.
 */
export const LADDER = Object.freeze([
  { name: '240p', height: 240, videoKbps: 400, codecs: 'avc1.42e01e,mp4a.40.2' },
  { name: '360p', height: 360, videoKbps: 800, codecs: 'avc1.42e01e,mp4a.40.2' },
  { name: '480p', height: 480, videoKbps: 1400, codecs: 'avc1.4d401f,mp4a.40.2' },
  { name: '720p', height: 720, videoKbps: 2800, codecs: 'avc1.4d401f,mp4a.40.2' },
  { name: '1080p', height: 1080, videoKbps: 5000, codecs: 'avc1.640028,mp4a.40.2' },
].map(Object.freeze));

/** Longest accepted upload: 12 hours. */
export const MAX_DURATION_MS = 12 * 3600 * 1000;

/**
 * Chooses the renditions for a source.
 * @param {{width: number, height: number}} source
 * @param {readonly object[]} [ladder]
 * @returns {{name: string, width: number, height: number, videoKbps: number, totalKbps: number, codecs: string}[]}
 * @throws {VideoError} 400 for bad dimensions or a source below the lowest rung
 */
export function planRenditions({ width, height }, ladder = LADDER) {
  if (!Number.isInteger(width) || !Number.isInteger(height) || width <= 0 || height <= 0 || width > 7680 || height > 4320) {
    throw new VideoError(400, 'width and height must be positive integers up to 7680x4320');
  }
  const rungs = ladder.filter((r) => r.height <= height);
  if (rungs.length === 0) throw new VideoError(400, `source is ${height} lines; the lowest rendition is ${ladder[0].height}p`);
  return rungs.map((r) => ({
    name: r.name,
    // Even width with the source's aspect ratio: 1920x1080 -> 426x240 for 240p.
    width: 2 * Math.round((r.height * width) / height / 2),
    height: r.height,
    videoKbps: r.videoKbps,
    totalKbps: r.videoKbps + AUDIO_KBPS,
    codecs: r.codecs,
  }));
}

/**
 * Checks upload metadata before any work is queued (also used when a
 * resumable upload session is opened, so a bad title fails before the
 * client sends gigabytes).
 * @param {{title?: unknown, width?: unknown, height?: unknown, durationMs?: unknown}} input
 * @returns {object[]} the planned renditions
 * @throws {VideoError} 400
 */
export function validateUpload({ title, width, height, durationMs } = {}) {
  if (typeof title !== 'string' || title.trim() === '' || title.length > 200) throw new VideoError(400, 'title must be 1-200 characters');
  if (!Number.isInteger(durationMs) || durationMs <= 0 || durationMs > MAX_DURATION_MS) throw new VideoError(400, 'durationMs must be a positive integer up to 12 hours');
  return planRenditions({ width, height });
}

/** Upload, job queue, retries and the resulting renditions. */
export class TranscodePipeline {
  /** @type {Map<string, object>} */
  #videos = new Map();
  /** @type {{videoId: string, rendition: string}[]} */
  #queue = [];

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {() => string} [options.ids] video id source
   * @param {number} [options.segmentMs]
   * @param {number} [options.gopMs]
   * @param {number} [options.maxAttempts] tries per job before the rung is dropped
   * @param {(job: {videoId: string, rendition: string, attempt: number}) => boolean} [options.fails]
   *   fault injection: return true to make that attempt fail
   */
  constructor({ clock = systemClock, ids = counterIds('v'), segmentMs = DEFAULT_SEGMENT_MS, gopMs = DEFAULT_GOP_MS, maxAttempts = 3, fails = () => false } = {}) {
    segmentTimeline(segmentMs, segmentMs, gopMs); // validates the pair once, up front
    Object.assign(this, { clock, ids, segmentMs, gopMs, maxAttempts, fails });
  }

  /**
   * Accepts an upload (its metadata; the bytes would go to object storage)
   * and queues one transcode job per planned rendition, lowest first.
   * @param {{title?: unknown, width?: unknown, height?: unknown, durationMs?: unknown}} input
   * @returns {object} the video's status
   * @throws {VideoError} 400 on bad input
   */
  upload({ title, width, height, durationMs } = {}) {
    const renditions = validateUpload({ title, width, height, durationMs });
    const id = this.ids();
    this.#videos.set(id, {
      id, title: title.trim(), source: { width, height, durationMs }, createdAt: this.clock.now(),
      renditions: new Map(renditions.map((r) => [r.name, { ...r, status: 'queued', attempts: 0, segments: [] }])),
    });
    for (const r of renditions) this.#queue.push({ videoId: id, rendition: r.name });
    return this.status(id);
  }

  /** @returns {number} jobs waiting */
  get pending() {
    return this.#queue.length;
  }

  /**
   * Runs one job (a worker picking a message off the queue).
   * @returns {{videoId: string, rendition: string, attempt: number, ok: boolean}|null} null when idle
   */
  runNext() {
    const job = this.#queue.shift();
    if (!job) return null;
    const r = this.#videos.get(job.videoId).renditions.get(job.rendition);
    r.attempts++;
    const attempt = r.attempts;
    if (this.fails({ ...job, attempt })) {
      // Retry at the back of the queue so one bad file cannot starve others.
      if (attempt < this.maxAttempts) this.#queue.push(job);
      else r.status = 'failed';
      return { ...job, attempt, ok: false };
    }
    const timeline = segmentTimeline(this.#videos.get(job.videoId).source.durationMs, this.segmentMs, this.gopMs);
    r.segments = encodeSegments(job.videoId, r, timeline);
    r.status = 'done';
    return { ...job, attempt, ok: true };
  }

  /**
   * Drops the queued jobs of a video (it was blocked before transcoding);
   * its unfinished renditions become `cancelled`.
   * @param {string} id
   * @returns {number} jobs removed
   */
  cancel(id) {
    const v = this.#require(id);
    const before = this.#queue.length;
    this.#queue = this.#queue.filter((j) => j.videoId !== id);
    for (const r of v.renditions.values()) if (r.status === 'queued') r.status = 'cancelled';
    return before - this.#queue.length;
  }

  /**
   * Queues the cancelled renditions of a video again (it was unblocked).
   * @param {string} id
   * @returns {number} jobs queued
   */
  resume(id) {
    let n = 0;
    for (const r of this.#require(id).renditions.values()) {
      if (r.status !== 'cancelled') continue;
      r.status = 'queued';
      this.#queue.push({ videoId: id, rendition: r.name });
      n++;
    }
    return n;
  }

  /**
   * Runs jobs until the queue is empty.
   * @returns {number} jobs run (attempts, including failed ones)
   */
  runUntilIdle() {
    let n = 0;
    while (this.runNext()) n++;
    return n;
  }

  #require(id) {
    const v = this.#videos.get(id);
    if (!v) throw new VideoError(404, 'video not found');
    return v;
  }

  /**
   * @param {string} id
   * @returns {boolean}
   */
  has(id) {
    return this.#videos.has(id);
  }

  /**
   * The video's state:
   *   processing  some jobs still queued
   *   ready       nothing queued and at least one rendition done
   *   failed      nothing queued and every rendition failed
   * `playable` turns true as soon as any rendition is done.
   * @param {string} id
   * @returns {{id: string, title: string, status: string, playable: boolean, source: object, renditions: object[]}}
   * @throws {VideoError} 404
   */
  status(id) {
    const v = this.#require(id);
    const rs = [...v.renditions.values()];
    const done = rs.filter((r) => r.status === 'done').length;
    const status = rs.some((r) => r.status === 'queued') ? 'processing' : done > 0 ? 'ready' : 'failed';
    return {
      id, title: v.title, status, playable: done > 0, source: { ...v.source }, createdAt: new Date(v.createdAt).toISOString(),
      renditions: rs.map(({ name, width, height, totalKbps, status: s, attempts, segments }) => ({ name, width, height, totalKbps, status: s, attempts, segments: segments.length })),
    };
  }

  /**
   * Finished renditions with their segments, lowest bitrate first.
   * @param {string} id
   * @returns {object[]}
   * @throws {VideoError} 404
   */
  renditions(id) {
    return [...this.#require(id).renditions.values()]
      .filter((r) => r.status === 'done')
      .map((r) => ({ ...r, segments: r.segments.map((s) => ({ ...s })) }));
  }

  /**
   * One finished rendition.
   * @param {string} id
   * @param {string} name
   * @returns {object|null}
   */
  rendition(id, name) {
    const r = this.#videos.get(id)?.renditions.get(name);
    return r && r.status === 'done' ? { ...r, segments: r.segments.map((s) => ({ ...s })) } : null;
  }
}
