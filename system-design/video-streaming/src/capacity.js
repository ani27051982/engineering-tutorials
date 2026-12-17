/**
 * Back-of-the-envelope capacity estimate for a video platform, as code so
 * the numbers in the README are reproducible (and pinned by a golden file).
 * Every input is an assumption, stated in the README.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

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
