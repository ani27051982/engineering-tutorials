/**
 * Prints every worked example (the same code that writes the golden
 * files), for `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * Author: Animesh Kumar Dubey
 */

import { SCENARIOS } from './scenarios.js';

const n = (x) => (typeof x === 'number' ? x.toLocaleString('en-US') : String(x));
const yes = (b) => (b ? 'yes' : 'no');

const sections = [
  ['1. From stateful to stateless, one step at a time (4 instances, round robin)', 'steps', (r) => [
    'step                                       logged out/8  checkout items/8  bot let through/100  upload reads failed/4  cron runs/10 ticks  notifications/16  stale price/4  old config/4  session after deploy  cart after deploy/2',
    ...[...r.rows, r.tokens].map((x) => `${x.step.padEnd(42)} ${String(x.loggedOutOf8).padStart(12)}  ${String(x.checkoutItemsOf8).padStart(16)}  ${String(x.botAllowedOf100).padStart(19)}  ${String(x.uploadReadsFailedOf4).padStart(21)}  ${String(x.cronRunsFor10Ticks).padStart(18)}  ${String(x.notificationsOf16).padStart(16)}  ${String(x.stalePriceOf4).padStart(13)}  ${String(x.instancesOnOldConfigOf4).padStart(12)}  ${yes(x.sessionSurvivesDeploy).padStart(20)}  ${String(x.cartItemsAfterDeployOf2).padStart(18)}`),
    `zombie leader (paused past its lease): without fencing tick 2 ran ${r.leader.withoutFencing.runsOfTick2} times; with fencing ${r.leader.withFencing.runsOfTick2} (${r.leader.withFencing.rejected} stale run refused, tokens ${r.leader.withFencing.tokens.a} < ${r.leader.withFencing.tokens.b})`,
    `claim per tick (setNX job:reminders:{tick}): ${r.onceMode.cronRunsFor10Ticks} runs for 10 ticks`,
  ]],
  ['2. Session store against signed tokens', 'sessions', (r) => [
    ...r.hops.whoami.map((x) => `GET /whoami, ${x.how.padEnd(44)} ${x.hops} hops, added p50 ${x.p50Ms} ms, p95 ${x.p95Ms} ms, p99 ${x.p99Ms} ms`),
    ...r.hops.cart.map((x) => `GET /cart,   ${x.how.padEnd(44)} ${x.hops} hops, added p50 ${x.p50Ms} ms, p95 ${x.p95Ms} ms, p99 ${x.p99Ms} ms`),
    ...r.size.rows.map((x) => `cookie with ${String(x.cartItems).padStart(2)} cart items in the token: ${n(x.tokenCookie)} bytes (session id cookie ${x.sessionIdCookie}); overhead ${n(x.overhead)} bytes per request`),
    `token overhead at 10,000 req/s: ${r.size.overheadMBpsAt10kRps} MB/s; cookie limit ${n(r.size.cookieLimitBytes)} bytes`,
    `key rotation at ${r.rotation.retireTooEarly.rotateAtMin} min, old key retired at ${r.rotation.retireTooEarly.retireAtMin} min: ${r.rotation.retireTooEarly.loggedOutEarly} of ${r.rotation.retireTooEarly.tokensIssued} users logged out early; retired at ${r.rotation.retireAfterOneLifetime.retireAtMin} min (one lifetime later): ${r.rotation.retireAfterOneLifetime.loggedOutEarly}`,
    ...r.revocation.map((x) => `logout, deny list ${x.denyList.padEnd(6)}: replayed token accepted ${x.acceptedRightAfterLogoutOf4}/4 right after (before pub/sub delivers), ${x.acceptedLater}/${x.acceptedLaterOf} over the next 16 min`),
  ]],
  ['3. Read-your-writes on a lagging replica', 'consistency', (r) => [
    r.setup,
    ...r.rows.map((x) => `replica lag ${String(x.lagMs).padEnd(5)} ms, reads from ${x.cartReads.padEnd(11)}: ${String(x.stalePct).padStart(5)}% stale, ${String(x.primaryPct).padStart(5)}% of reads on the primary`),
    `failover with ${r.failover.replicaLagMs} ms lag at ${n(r.failover.cartAddsPerSec)} cart adds/s (${n(r.failover.storeWritesPerSec)} store writes/s): ${r.failover.lostWrites} writes lost, ${r.failover.itemsLost} of ${n(r.failover.itemsAcked)} acknowledged cart items gone`,
  ]],
  ['4. Sharding the session store, rebalancing and hot keys', 'store_scaling', (r) => [
    `add a 5th shard to 4: ring moves ${r.addOneShard.ring.movedPct}% of 100,000 session keys, hash mod N ${r.addOneShard.modulo.movedPct}%`,
    ...r.rebalance.map((x) => `${x.router.padEnd(6)} ${x.copy ? 'with copy   ' : 'without copy'}: ${x.sessionsFoundPct}% of sessions still found; keys per shard max/mean ${x.maxOverMeanBefore} -> ${x.maxOverMeanAfter}`),
    ...r.hotKeys.map((x) => `config ${x.config.padEnd(16)}: ${n(x.opsPerSec)} store ops/s, busiest shard ${x.busiestShardOverMean}x the mean; top keys ${x.top.map((t) => `${t.key} ${n(t.opsPerSec)}/s (${t.sharePct}%)`).join(', ')}`),
  ]],
  ['5. One instance leaves a fleet of 4 (SIGTERM at 10 s)', 'shutdown', (r) => [
    r.setup,
    ...r.rows.map((x) => `${x.mode.padEnd(11)} pre-stop ${String(x.preStopMs).padStart(4)} ms: ${String(x.refused).padStart(3)} refused, ${x.cut} cut, left the rotation after ${x.leftRotationAfterSec} s, exited after ${x.exitedAfterSec} s`),
  ]],
  ['6. Capacity plan', 'capacity', (r) => r.at.map((x) => `${String(x.multiplier).padStart(3)}x: ${n(x.peakRps)} req/s peak, ${n(x.instancesZoneSafe)} instances (zone-safe), ${n(x.storeOpsPerSec)} store ops/s on ${x.shards} shards (${n(x.storeGB)} GB with replicas), tokens +${x.tokenMBps} MB/s, pub/sub broadcast ${n(x.broadcastDeliveriesPerSec)} deliveries/s vs targeted ${n(x.targetedDeliveriesPerSec)}, deny list ${n(x.denyListEntries)} entries (${x.denyListMB} MB), uploads ${x.uploadsTBPerYear} TB/year`)],
];

for (const [title, name, show] of sections) {
  console.log(`\n${title}`);
  for (const line of show(await SCENARIOS[name]())) console.log(`  ${line}`);
}
