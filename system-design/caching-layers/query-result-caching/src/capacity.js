/**
 * Back-of-the-envelope plan for a query cache in front of a shop, at 1x, 10x
 * and 100x. Pure arithmetic from the assumptions below, so the numbers in
 * the README can be reproduced (capacity.json). The three measured inputs
 * come from the lesson's own runs, and a regression test checks that they
 * still equal the golden files.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

/** What the plan assumes. */
export const ASSUMPTIONS = Object.freeze({
  peakReadsPerSec: 50_000,
  writesPerRead: 0.04, // the mix of the load test: 40 writes for 1,000 reads
  categories: 200,
  cachedQueriesPerCategory: 2_500,
  bytesPerEntry: 2_000, // a page of 10 rows, its footprint and its index references
  measured: {
    hitPct: 90.9, // load_test.json, range tags, index
    groupHitPct: 62.8, // load_test.json, group versions
    nodesPerWrite: 37.7, // scaling.json, 50,000 cached queries over 20 categories
    testedPerWrite: 41.4,
  },
  cacheNode: { readsPerSec: 40_000, memoryGB: 16, stepsPerSec: 5_000_000 },
  dbReplicaQueriesPerSec: 5_000,
});

/** One scale; the shop grows by adding categories, so a category keeps its size. */
export function planAt(multiplier, a = ASSUMPTIONS) {
  const reads = a.peakReadsPerSec * multiplier;
  const writes = reads * a.writesPerRead;
  const entries = a.categories * multiplier * a.cachedQueriesPerCategory;
  const memoryGB = (entries * a.bytesPerEntry) / 1e9;
  const nodes = Math.max(2, Math.ceil(reads / a.cacheNode.readsPerSec), Math.ceil(memoryGB / a.cacheNode.memoryGB));
  const toDatabase = (hitPct) => Math.round(reads * (1 - hitPct / 100));
  const replicas = (perSec) => Math.ceil(perSec / a.dbReplicaQueriesPerSec);
  const steps = writes * (a.measured.nodesPerWrite + a.measured.testedPerWrite);
  return {
    multiplier,
    readsPerSec: reads,
    writesPerSec: writes,
    cachedQueries: entries,
    memoryGB,
    cacheNodes: nodes,
    dbQueriesPerSec: { noCache: reads, groupVersions: toDatabase(a.measured.groupHitPct), rangeTags: toDatabase(a.measured.hitPct) },
    dbReplicas: { noCache: replicas(reads), groupVersions: replicas(toDatabase(a.measured.groupHitPct)), rangeTags: replicas(toDatabase(a.measured.hitPct)) },
    matchingStepsPerSec: Math.round(steps),
    matchingCores: Math.ceil((10 * steps) / a.cacheNode.stepsPerSec) / 10,
    // Placed by query, every node must see every change. Placed by category, at most three owners do.
    feedMessagesPerSec: { byQuery: writes * nodes, byCategory: writes * Math.min(3, nodes) },
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan(a = ASSUMPTIONS) {
  return { assumptions: a, at: [1, 10, 100].map((m) => planAt(m, a)) };
}
