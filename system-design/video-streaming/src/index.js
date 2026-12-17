/**
 * Wires the pieces together and, when run directly, starts the server
 * (with JSON request logs on stdout and the view-count aggregation job
 * running every 5 seconds).
 *
 *   PORT=18019 node src/index.js
 *   curl -s -XPOST localhost:18019/videos -H 'content-type: application/json' \
 *        -d '{"title":"demo","width":1280,"height":720,"durationMs":10000}'
 *   curl -s  localhost:18019/videos/v1/master.m3u8
 *   curl -si localhost:18019/videos/v1/240p/segment-0.ts -H 'Range: bytes=0-99'   # 206
 *   curl -s  localhost:18019/metrics
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { systemClock } from './clock.js';
import { createLogger } from './log.js';
import { TranscodePipeline } from './pipeline.js';
import { VideoService, createServer } from './service.js';

export { AbrController, ThroughputEstimator, simulateSession } from './abr.js';
export { estimate as estimateCapacity, scaleEstimate } from './capacity.js';
export { ByteLru, CdnNetwork, Origin } from './cdn.js';
export { ManualClock, systemClock } from './clock.js';
export { VideoError, counterIds, fnv1a, hash32, mulberry32 } from './errors.js';
export { bandwidth, masterPlaylist, mediaPlaylist, parsePlaylist } from './hls.js';
export { AUDIO_KBPS, LADDER, TranscodePipeline, planRenditions } from './pipeline.js';
export { contentRange, parseRange } from './range.js';
export { complexity, encodeSegments, segmentBytes, segmentTimeline } from './segmenter.js';
export { VideoService, createHandler, createServer, routeOf } from './service.js';
export { CLASS_WEIGHTS, Heap, RENDITION_COST, TranscodeScheduler, backoffMs } from './dag.js';
export { Catalog, FeedService } from './feed.js';
export { createLogger, requestIdFrom, silentLogger } from './log.js';
export { Counter, Gauge, Histogram, Registry, percentile } from './metrics.js';
export { HashRing } from './partition.js';
export { PublishStateMachine, STATES, TRANSITIONS } from './publish.js';
export { TieredCdn } from './tiered-cdn.js';
export { UploadStore, parseChecksum } from './upload.js';
export { ViewCounter } from './views.js';

/**
 * Builds a fully wired, in-memory video service.
 * @param {object} [options]
 * @param {{now(): number}} [options.clock]
 * @param {boolean} [options.autoTranscode=true]
 * @param {string[]} [options.pops]
 * @param {number} [options.edgeCapacityBytes]
 * @param {number} [options.shieldCapacityBytes]
 * @param {(job: object) => boolean} [options.fails] transcode fault injection
 * @param {object} [options.rest] passed to VideoService (metrics, logger, views, uploads,
 *   blockedFingerprints, adminToken, feedBudgetMs, feedLatency)
 * @returns {VideoService}
 */
export function buildApp({ clock = systemClock, autoTranscode = true, pops, edgeCapacityBytes, shieldCapacityBytes, fails, ...rest } = {}) {
  const pipeline = new TranscodePipeline({ clock, ...(fails ? { fails } : {}) });
  return new VideoService({ pipeline, autoTranscode, pops, edgeCapacityBytes, shieldCapacityBytes, ...rest });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 18019);
  const logger = createLogger({ base: { service: 'video-streaming' } });
  const app = buildApp({ logger, adminToken: process.env.ADMIN_TOKEN ?? null });
  // The periodic job that makes new views visible on the page.
  setInterval(() => app.aggregateViews(), 5000).unref();
  setInterval(() => app.uploads.expire(), 60_000).unref();
  createServer(app).listen(port, () => logger.info('listening', { port }));
}
