/**
 * Wires the pieces together and, when run directly, starts the server.
 *
 *   PORT=8080 node src/index.js
 *   curl -s -XPOST localhost:8080/videos -H 'content-type: application/json' \
 *        -d '{"title":"demo","width":1280,"height":720,"durationMs":10000}'
 *   curl -s  localhost:8080/videos/v1/master.m3u8
 *   curl -si localhost:8080/videos/v1/240p/segment-0.ts -H 'Range: bytes=0-99'   # 206
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { systemClock } from './clock.js';
import { TranscodePipeline } from './pipeline.js';
import { VideoService, createServer } from './service.js';

export { AbrController, ThroughputEstimator, simulateSession } from './abr.js';
export { estimate as estimateCapacity } from './capacity.js';
export { ByteLru, CdnNetwork, Origin } from './cdn.js';
export { ManualClock, systemClock } from './clock.js';
export { VideoError, counterIds, fnv1a, hash32, mulberry32 } from './errors.js';
export { bandwidth, masterPlaylist, mediaPlaylist, parsePlaylist } from './hls.js';
export { AUDIO_KBPS, LADDER, TranscodePipeline, planRenditions } from './pipeline.js';
export { contentRange, parseRange } from './range.js';
export { complexity, encodeSegments, segmentBytes, segmentTimeline } from './segmenter.js';
export { VideoService, createHandler, createServer } from './service.js';

/**
 * Builds a fully wired, in-memory video service.
 * @param {object} [options]
 * @param {{now(): number}} [options.clock]
 * @param {boolean} [options.autoTranscode=true]
 * @param {string[]} [options.pops]
 * @param {number} [options.edgeCapacityBytes]
 * @param {number} [options.shieldCapacityBytes]
 * @param {(job: object) => boolean} [options.fails] transcode fault injection
 * @returns {VideoService}
 */
export function buildApp({ clock = systemClock, autoTranscode = true, pops, edgeCapacityBytes, shieldCapacityBytes, fails } = {}) {
  const pipeline = new TranscodePipeline({ clock, ...(fails ? { fails } : {}) });
  return new VideoService({ pipeline, autoTranscode, pops, edgeCapacityBytes, shieldCapacityBytes });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 8080);
  createServer(buildApp()).listen(port, () => console.log(`video-streaming listening on :${port}`));
}
