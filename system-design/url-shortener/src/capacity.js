/**
 * Back-of-the-envelope capacity estimate for a URL shortener, as code so
 * the numbers in the README are reproducible (and pinned by a golden file).
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

const SECONDS_PER_MONTH = 30 * 24 * 3600;

/**
 * @param {object} [input]
 * @param {number} [input.newUrlsPerMonth=100e6]
 * @param {number} [input.readWriteRatio=100] redirects per new URL
 * @param {number} [input.years=5] retention
 * @param {number} [input.bytesPerRecord=500] code + long URL + metadata
 * @param {number} [input.peakFactor=3] peak traffic over average
 * @param {number} [input.hotFraction=0.2] share of a day's distinct links worth caching (80/20 rule)
 * @returns {object} rounded estimates
 */
export function estimate({ newUrlsPerMonth = 100e6, readWriteRatio = 100, years = 5, bytesPerRecord = 500, peakFactor = 3, hotFraction = 0.2 } = {}) {
  const writesPerSecond = newUrlsPerMonth / SECONDS_PER_MONTH;
  const readsPerSecond = writesPerSecond * readWriteRatio;
  const totalUrls = newUrlsPerMonth * 12 * years;
  const storageBytes = totalUrls * bytesPerRecord;
  const readsPerDay = readsPerSecond * 86_400;
  // Cache the hot share of a day's requests' records.
  const cacheBytes = readsPerDay * hotFraction * bytesPerRecord;
  // Shortest base62 length whose code space covers every URL we will store.
  let codeLength = 1;
  while (62 ** codeLength < totalUrls) codeLength++;
  return {
    writesPerSecond: Math.round(writesPerSecond),
    readsPerSecond: Math.round(readsPerSecond),
    peakReadsPerSecond: Math.round(readsPerSecond * peakFactor),
    totalUrls,
    storageGB: Math.round(storageBytes / 1e9),
    cacheGBPerDay: Math.round(cacheBytes / 1e9),
    minCodeLength: codeLength,
  };
}
