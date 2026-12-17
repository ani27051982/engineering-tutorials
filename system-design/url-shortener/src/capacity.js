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

/**
 * Capacity plan for a large deployment, including the parts the basic
 * estimate leaves out: replicas, shards, app servers, click events and
 * bandwidth. Pinned by tests/regression/golden/capacity_at_scale.json.
 * @param {object} [input]
 * @param {number} [input.newUrlsPerMonth=1e9]
 * @param {number} [input.readWriteRatio=100]
 * @param {number} [input.years=5]
 * @param {number} [input.bytesPerRecord=500]
 * @param {number} [input.peakFactor=3]
 * @param {number} [input.cacheHitRatio=0.9] share of redirects answered by the app-server caches
 * @param {number} [input.replicas=3] copies of every row (primary + 2 followers)
 * @param {number} [input.shardBytes=1e12] data per shard before splitting (1 TB)
 * @param {number} [input.readsPerShard=3000] reads/s one shard (3 nodes) serves with headroom
 * @param {number} [input.redirectsPerAppServer=5000] redirects/s per app server at 50% CPU
 * @param {number} [input.clickEventBytes=100] one click event, compressed
 * @param {number} [input.responseBytes=400] one redirect response (headers only)
 * @returns {object} rounded estimates
 */
export function scaleEstimate({
  newUrlsPerMonth = 1e9,
  readWriteRatio = 100,
  years = 5,
  bytesPerRecord = 500,
  peakFactor = 3,
  cacheHitRatio = 0.9,
  replicas = 3,
  shardBytes = 1e12,
  readsPerShard = 3000,
  redirectsPerAppServer = 5000,
  clickEventBytes = 100,
  responseBytes = 400,
} = {}) {
  const writes = newUrlsPerMonth / SECONDS_PER_MONTH;
  const reads = writes * readWriteRatio;
  const peakReads = reads * peakFactor;
  const totalUrls = newUrlsPerMonth * 12 * years;
  const storageBytes = totalUrls * bytesPerRecord * replicas;
  const peakDbReads = peakReads * (1 - cacheHitRatio);
  const pow2 = (n) => 2 ** Math.ceil(Math.log2(Math.max(1, n)));
  const shardsForData = Math.ceil((totalUrls * bytesPerRecord) / shardBytes);
  const shardsForReads = Math.ceil(peakDbReads / readsPerShard);
  const clickBytesPerDay = reads * 86_400 * clickEventBytes;
  return {
    writesPerSecond: Math.round(writes),
    peakWritesPerSecond: Math.round(writes * peakFactor),
    readsPerSecond: Math.round(reads),
    peakReadsPerSecond: Math.round(peakReads),
    peakDbReadsPerSecond: Math.round(peakDbReads),
    totalUrlsBillions: Math.round(totalUrls / 1e9),
    // Share of the 62^7 (3.52 trillion) 7-character codes used after `years`.
    sevenCharSpaceUsedPct: Math.round((1000 * totalUrls) / 62 ** 7) / 10,
    storageTBWithReplicas: Math.round(storageBytes / 1e12),
    newStorageGBPerDay: Math.round((writes * 86_400 * bytesPerRecord * replicas) / 1e9),
    shards: pow2(Math.max(shardsForData, shardsForReads)),
    shardsNeededForData: shardsForData,
    shardsNeededForReads: shardsForReads,
    databaseNodes: pow2(Math.max(shardsForData, shardsForReads)) * replicas,
    appServersAtPeak: Math.ceil(peakReads / redirectsPerAppServer),
    clickEventsGBPerDay: Math.round(clickBytesPerDay / 1e9),
    clickEventsTBPerYear: Math.round((clickBytesPerDay * 365) / 1e12),
    egressMBPerSecondAtPeak: Math.round((peakReads * responseBytes) / 1e6),
  };
}
