/**
 * Segmenting: cutting each rendition into fixed-duration chunks.
 *
 * HTTP streaming (HLS, DASH) never sends "the video file". It sends a list
 * of small files, each a few seconds long, so that a player can
 *   - start after downloading one chunk instead of the whole file,
 *   - switch quality at any chunk boundary (adaptive bitrate), and
 *   - fetch every chunk with a plain, cacheable HTTP GET (CDN friendly).
 *
 * A chunk must start with a keyframe (an I-frame that decodes on its own),
 * otherwise the player cannot start decoding there, nor switch to another
 * rendition there. Encoders place a keyframe every GOP ("group of
 * pictures"), so the segment duration must be a whole number of GOPs and
 * every rendition must use the same GOP: then chunk N of 240p and chunk N
 * of 1080p cover exactly the same time range.
 *
 * The encoder is simulated: a segment's size is bitrate x duration, scaled
 * by a deterministic "scene complexity" (action scenes need more bits than
 * a talking head), so peak and average bandwidth differ like they do in a
 * real encode.
 * @module segmenter
 *
 * @author Animesh Kumar Dubey
 */

import { VideoError, hash32 } from './errors.js';

/** Default chunk length. Apple's HLS authoring guidance suggests about 6 s; 2-6 s is common. */
export const DEFAULT_SEGMENT_MS = 4000;
/** Default keyframe interval. */
export const DEFAULT_GOP_MS = 2000;
/** Complexity factors fall in [MIN_COMPLEXITY, MIN_COMPLEXITY + COMPLEXITY_SPAN). */
export const MIN_COMPLEXITY = 0.6;
export const COMPLEXITY_SPAN = 0.8;

/**
 * Splits a duration into keyframe-aligned segments; the last may be shorter.
 * @param {number} durationMs
 * @param {number} [segmentMs]
 * @param {number} [gopMs]
 * @returns {{index: number, startMs: number, durationMs: number}[]}
 * @throws {VideoError} 400 for non-positive values or a segment that is not a whole number of GOPs
 */
export function segmentTimeline(durationMs, segmentMs = DEFAULT_SEGMENT_MS, gopMs = DEFAULT_GOP_MS) {
  for (const [name, v] of [['durationMs', durationMs], ['segmentMs', segmentMs], ['gopMs', gopMs]]) {
    if (!Number.isInteger(v) || v <= 0) throw new VideoError(400, `${name} must be a positive integer`);
  }
  if (segmentMs % gopMs !== 0) throw new VideoError(400, `segmentMs (${segmentMs}) must be a multiple of the keyframe interval (${gopMs})`);
  const out = [];
  for (let start = 0, index = 0; start < durationMs; start += segmentMs, index++) {
    out.push({ index, startMs: start, durationMs: Math.min(segmentMs, durationMs - start) });
  }
  return out;
}

/**
 * Deterministic scene complexity of one segment of one video. It depends on
 * the video and the segment, not on the rendition: a hard scene is hard at
 * every resolution.
 * @param {string} videoId
 * @param {number} index
 * @returns {number} a factor in [0.6, 1.4)
 */
export function complexity(videoId, index) {
  return MIN_COMPLEXITY + (COMPLEXITY_SPAN * hash32(`${videoId}#${index}`)) / 2 ** 32;
}

/**
 * Simulates encoding one rendition: the size of each segment.
 * kbps x ms = bits (1 kbps is 1 bit per ms), / 8 = bytes.
 * @param {string} videoId
 * @param {{totalKbps: number}} rendition video + audio bitrate
 * @param {{index: number, durationMs: number}[]} timeline
 * @returns {{index: number, durationMs: number, bytes: number}[]}
 */
export function encodeSegments(videoId, rendition, timeline) {
  return timeline.map(({ index, durationMs }) => ({
    index,
    durationMs,
    bytes: Math.max(1, Math.round(((rendition.totalKbps * durationMs) / 8) * complexity(videoId, index))),
  }));
}

/**
 * The bytes of one segment: a readable header, then a reproducible
 * pseudo-random fill (xorshift32), so range requests can be checked
 * byte for byte without storing any media.
 * @param {string} videoId
 * @param {string} rendition
 * @param {number} index
 * @param {number} size
 * @returns {Buffer}
 */
export function segmentBytes(videoId, rendition, index, size) {
  const buf = Buffer.alloc(size);
  const header = Buffer.from(`SEGMENT ${videoId}/${rendition}/${index}\n`);
  header.copy(buf, 0, 0, Math.min(header.length, size));
  let x = hash32(`${videoId}/${rendition}/${index}`) || 1;
  for (let i = header.length; i < size; i++) {
    x ^= x << 13;
    x ^= x >>> 17;
    x ^= x << 5;
    buf[i] = x & 0xff;
  }
  return buf;
}
