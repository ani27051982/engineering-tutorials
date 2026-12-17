/**
 * Back-of-the-envelope capacity estimate for a video platform, as code so
 * the numbers in the README are reproducible (and pinned by a golden file).
 * Every input is an assumption, stated in the README.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

import { RENDITION_COST } from './dag.js';
import { AUDIO_KBPS, LADDER } from './pipeline.js';

const SECONDS_PER_DAY = 86_400;

/**
 * @param {object} [input]
 * @param {number} [input.uploadsPerDay=1e6]
 * @param {number} [input.averageUploadMinutes=5]
 * @param {number} [input.viewsPerDay=200e6]
 * @param {number} [input.averageWatchMinutes=10]
 * @param {number} [input.averageDeliveredKbps=2500] what players end up streaming on average
 * @param {number} [input.peakFactor=2] evening peak over the daily average
 * @param {number} [input.cdnHitRatio=0.95] share of bytes served by the CDN
 * @param {number} [input.encodeSpeed=1] minutes of one rendition one core encodes per minute
 * @returns {object} rounded estimates
 */
export function estimate({
  uploadsPerDay = 1e6, averageUploadMinutes = 5, viewsPerDay = 200e6, averageWatchMinutes = 10,
  averageDeliveredKbps = 2500, peakFactor = 2, cdnHitRatio = 0.95, encodeSpeed = 1,
} = {}) {
  const ladderKbps = LADDER.reduce((sum, r) => sum + r.videoKbps + AUDIO_KBPS, 0);
  const uploadMinutes = uploadsPerDay * averageUploadMinutes;
  // Every rung of the ladder is stored: kbps x 60 s / 8 = kB per minute.
  const storageBytesPerDay = uploadMinutes * ((ladderKbps * 1000 * 60) / 8);
  const egressBits = viewsPerDay * averageWatchMinutes * 60 * averageDeliveredKbps * 1000;
  const egressTbps = egressBits / SECONDS_PER_DAY / 1e12;
  const encodeCoreMinutes = (uploadMinutes * LADDER.length) / encodeSpeed;
  return {
    ladderKbps,
    uploadMinutesPerDay: uploadMinutes,
    storageTBPerDay: Math.round(storageBytesPerDay / 1e12),
    storagePBPerYear: Math.round((storageBytesPerDay * 365) / 1e15),
    egressPBPerDay: Math.round(egressBits / 8 / 1e15 * 10) / 10,
    averageEgressTbps: Math.round(egressTbps * 10) / 10,
    peakEgressTbps: Math.round(egressTbps * peakFactor * 10) / 10,
    peakOriginEgressTbps: Math.round(egressTbps * peakFactor * (1 - cdnHitRatio) * 100) / 100,
    encodeCores: Math.ceil(encodeCoreMinutes / (24 * 60)),
  };
}

/**
 * Capacity plan at YouTube scale, and at 10x and 100x of it.
 *
 * Default inputs are public orders of magnitude: about 500 hours of video
 * uploaded every minute and about 1 billion hours watched every day (both
 * figures YouTube has published). The rest are stated assumptions.
 * @param {object} [input]
 * @param {number} [input.factor=1] multiplies uploads and watching
 * @param {number} [input.uploadHoursPerMinute=500]
 * @param {number} [input.watchHoursPerDay=1e9]
 * @param {number} [input.averageDeliveredKbps=2500]
 * @param {number} [input.peakFactor=2] evening peak over the daily average
 * @param {number} [input.sourceKbps=8000] the original upload, kept for re-encodes
 * @param {number} [input.storageOverhead=1.5] erasure coding (for example 6 data + 3 parity)
 * @param {number} [input.cdnHitRatio=0.98] bytes served by edge and regional tiers
 * @param {number} [input.shieldHitRatio=0.8] of what reaches the shield
 * @param {number} [input.edgeServerGbps=50] what one edge cache server delivers
 * @param {number} [input.averageViewMinutes=10]
 * @param {number} [input.counterWritesPerNode=20000] view increments one counter node absorbs per second
 * @param {number} [input.encodeUtilisation=0.7] busy share of a transcode worker
 * @returns {object} rounded estimates
 */
export function scaleEstimate({
  factor = 1, uploadHoursPerMinute = 500, watchHoursPerDay = 1e9, averageDeliveredKbps = 2500, peakFactor = 2, sourceKbps = 8000,
  storageOverhead = 1.5, cdnHitRatio = 0.98, shieldHitRatio = 0.8, edgeServerGbps = 50, averageViewMinutes = 10,
  counterWritesPerNode = 20_000, encodeUtilisation = 0.7,
} = {}) {
  const uploadHoursPerDay = uploadHoursPerMinute * 1440 * factor;
  const gbPerHour = (kbps) => (kbps * 1000 * 3600) / 8 / 1e9;
  const perRendition = Object.fromEntries(LADDER.map((r) => [r.name, Math.round(gbPerHour(r.videoKbps + AUDIO_KBPS) * 1000) / 1000]));
  const ladderGbPerHour = LADDER.reduce((s, r) => s + gbPerHour(r.videoKbps + AUDIO_KBPS), 0);
  const storedGbPerHour = (ladderGbPerHour + gbPerHour(sourceKbps)) * storageOverhead;
  const storagePBPerDay = (uploadHoursPerDay * storedGbPerHour) / 1e6;
  const concurrentViewers = (watchHoursPerDay * factor) / 24;
  const avgTbps = (concurrentViewers * averageDeliveredKbps * 1000) / 1e12;
  const peakTbps = avgTbps * peakFactor;
  const toShieldTbps = peakTbps * (1 - cdnHitRatio);
  // Worker-seconds per second of video for the whole ladder (dag.js).
  const encodeCostPerSecond = LADDER.reduce((s, r) => s + RENDITION_COST[r.name], 0);
  const encodeWorkers = (uploadHoursPerDay * 3600 * encodeCostPerSecond) / 86_400 / encodeUtilisation;
  const viewsPerSecondPeak = ((watchHoursPerDay * factor * 60) / averageViewMinutes / 86_400) * peakFactor;
  const r1 = (x) => Math.round(x * 10) / 10;
  return {
    factor,
    uploadHoursPerMinute: uploadHoursPerMinute * factor,
    uploadHoursPerDay,
    storageGbPerHourByRendition: perRendition,
    ladderGbPerHour: Math.round(ladderGbPerHour * 100) / 100,
    storedGbPerHourWithSourceAndCoding: Math.round(storedGbPerHour * 100) / 100,
    storagePBPerDay: r1(storagePBPerDay),
    storageEBPerYear: Math.round((storagePBPerDay * 365) / 1000 * 100) / 100,
    concurrentViewersAvgMillions: r1(concurrentViewers / 1e6),
    egressTbpsAvg: Math.round(avgTbps),
    egressTbpsPeak: Math.round(peakTbps),
    shieldIngressTbpsPeak: r1(toShieldTbps),
    originEgressTbpsPeak: Math.round(toShieldTbps * (1 - shieldHitRatio) * 100) / 100,
    edgeServersAtPeak: Math.ceil((peakTbps * 1000) / edgeServerGbps),
    transcodeWorkers: Math.ceil(encodeWorkers),
    viewEventsPerSecondPeak: Math.round(viewsPerSecondPeak),
    counterNodes: Math.ceil(viewsPerSecondPeak / counterWritesPerNode),
  };
}
