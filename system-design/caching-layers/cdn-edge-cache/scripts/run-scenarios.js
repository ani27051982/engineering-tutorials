/**
 * Prints every worked example (the same code that writes the golden
 * files), for `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import {
  cacheKeysScenario, capacityScenario, edgeComputeScenario, httpSemanticsScenario, invalidationScenario, scalingScenario, tiersScenario,
} from './scenarios.js';

const sections = [
  ['1. Cache-Control, Vary and the life of one cached article', httpSemanticsScenario, (r) => [
    ...r.policies.map((p) => `${p.path.padEnd(24)} ${p.storable ? `edge ${p.edgeTtlSec} s, browser ${p.browserTtlSec} s${p.swrSec ? `, s-w-r ${p.swrSec} s` : ''}${p.sieSec ? `, s-i-e ${p.sieSec} s` : ''}` : `not stored (${p.reason})`}`),
    ...r.vary.map((v) => `Accept-Encoding ${JSON.stringify(v.acceptEncoding).padEnd(22)} -> ${v.normalised.padEnd(8)} ${v.cache.padEnd(5)} ${v.bytes} bytes`),
    ...r.life.map((l) => `t=${String(l.atSec).padStart(3)} s ${l.cache.toUpperCase().padEnd(11)} ${String(l.status)} age ${l.age ?? '-'} v${l.version ?? '-'} ${String(l.ms).padStart(4)} ms, origin requests ${l.originRequests}: ${l.note}`),
    `client revalidation: ${r.clientRevalidation.firstStatus} ${r.clientRevalidation.firstBytes} bytes, then ${r.clientRevalidation.secondStatus} ${r.clientRevalidation.secondBytes} bytes`,
  ]],
  ['2. Cache keys and the byte LRU', cacheKeysScenario, (r) => [
    ...r.examples.map((e) => `${(e.host + ' ' + e.target).padEnd(66)} -> ${e.key}`),
    ...r.hitRatio.map((h) => `${h.key.padEnd(16)} ${h.distinctKeys} keys for ${r.requests} requests, hit ratio ${h.hitPct}%, origin ${h.originRequests}`),
    `LRU 1 MB: 400 thumbnails -> ${r.lru.afterThumbs.bytes} bytes; a 250 KB hero image evicts ${r.lru.afterHero.evictions} cold thumbnails (the touched one stays: ${r.lru.afterHero.thumb0Kept}); a 40 MB video is refused: ${!r.lru.afterVideo.stored}`,
  ]],
  ['3. A flash crowd: shields and request collapsing', tiersScenario, (r) => [
    ...r.burst.map((b) => `${b.config.padEnd(34)} ${b.requests} requests -> ${String(b.originRequests).padStart(3)} at the origin, p50 ${b.p50Ms} ms, p99 ${b.p99Ms} ms`),
    ...r.ages.map((a) => `t=${a.atSec} s ${a.pop}: X-Cache ${a.xCache}, X-Served-By ${a.servedBy}, Age ${a.age}`),
  ]],
  ['4. Invalidation', invalidationScenario, (r) => [
    `purge by URL removed ${r.removed.byUrl.objects} objects, by tag ${r.removed.byTag.objects}`,
    ...r.strategies.map((s) => `${s.strategy.padEnd(44)} ${String(s.staleReads).padStart(3)} of ${s.reads} reads stale, last at ${s.lastStaleMs ?? '-'} ms, done at ${s.completedMs ?? '-'} ms`),
    ...r.deploys.map((d) => `deploy, ${d.mode.padEnd(17)} ${d.oldRelease} pages still on the old release, ${d.broken} broken (HTML and script from different releases)`),
    ...r.softPurge.map((s) => `${s.mode} purge of an unchanged article: ${s.originRequests} origin requests, ${s.originBytes} bytes, ${s.origin304} answered 304, ${s.staleServed} stale answers`),
  ]],
  ['5. Edge compute', edgeComputeScenario, (r) => [
    `geo: ${r.geo.map((g) => `${g.country} -> ${g.location}`).join(', ')} (origin requests: ${r.originRequestsForRedirects})`,
    `A/B: ${r.ab.users} users, ${r.ab.variantBPct}% in B, ${r.ab.stickyUsers} always saw one variant, ${r.ab.originRequests} origin requests, ${r.ab.cachedVariants} cached variants`,
    ...r.signedUrls.cases.map((c) => `${c.case.padEnd(48)} ${c.status} ${c.cache}`),
    ...r.poison.map((p) => `${p.setup.padEnd(36)} victim got: ${p.victimGot}`),
  ]],
  ['6. Scaling inside a PoP', scalingScenario, (r) => [
    `keys per server ${JSON.stringify(r.hashing.perServer)}; add a 5th server: ${r.hashing.addServer.ringMovedPct}% move (ideal ${r.hashing.addServer.idealPct}%, mod N ${r.hashing.addServer.moduloMovedPct}%)`,
    ...r.routing.map((x) => `${x.routing.padEnd(16)} hit ${x.hitPct}%, origin ${x.originRequests}, ${x.copiesPerObject} copies per object`),
    ...r.hot.map((x) => `${x.config.padEnd(38)} busiest server ${x.busiestServerPct}% of requests`),
    `crash: ${r.crash.at}; hit ratio after it ${r.crash.hitPctAfterCrash}%`,
  ]],
  ['7. Capacity', capacityScenario, (r) => r.at.map((a) => `${String(a.multiplier).padStart(3)}x: ${a.peakReqPerSec.toLocaleString('en-US')} req/s at peak, ${a.peakEgressGbps} Gbit/s, ${a.pops} PoPs x ${a.serversPerPop} servers, origin ${a.originReqPerSec.warm.toLocaleString('en-US')} req/s warm, ${a.originReqPerSec.cold.toLocaleString('en-US')} cold`)],
];

for (const [title, fn, lines] of sections) {
  console.log(`\n== ${title}`);
  for (const l of lines(await fn())) console.log(`  ${l}`);
}
console.log('\nOK: every worked example ran');
