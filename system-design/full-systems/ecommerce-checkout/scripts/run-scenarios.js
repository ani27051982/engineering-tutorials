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
const usd = (c) => (c === null || c === undefined ? '-' : `$${(c / 100).toFixed(2)}`);
const on = (b) => (b ? 'on ' : 'off');
const items = (lines) => lines.map((l) => `${l.sku} x${l.qty}`).join(', ');

const sections = [
  ['1. Carts', 'cart', (r) => [
    ...r.merge.conflicts.map((c) => `merge on login: ${c.sku} guest ${c.guest} + user ${c.user} -> ${c.result} (${c.rule})`),
    `merged cart: ${items(r.merge.lines)}`,
    ...r.retriedLogin.map((x) => `login sent twice, merge marker ${on(x.mergeMarker)}: ${x.merges} merges, mug qty ${x.mugQty} (expected ${x.expected})`),
    ...r.concurrentAdds.map((x) => `two devices add at once, ${x.casWrites ? 'atomic update  ' : 'read then write'}: cart has ${x.lines.join(', ')}`),
    ...r.stalePrice.map((x) => `tee $19.99 -> $24.99 while in the cart, re-validation ${on(x.revalidate)}: first answer ${x.firstAnswer}, charged ${usd(x.chargedCents)} (${usd(x.staleCents)} under the current price)`),
    `abandonment sweeps at ${r.abandonment.afterMin.join(', ')} min: ${r.abandonment.events.join(', ')} CartAbandoned events`,
  ]],
  ['2. Pricing: promotions and tax', 'pricing', (r) => [
    `cart ${items(r.cart)}; entered ${r.entered.join(', ')}; candidates ${r.candidates.join(', ')}`,
    `best combination (${r.best.considered} tried, ${r.best.valid} valid): ${r.best.codes.join(' + ')} = ${usd(r.best.totalDiscountCents)} off`,
    `greedy (largest alone first): ${r.greedy.codes.join(' + ')} = ${usd(r.greedy.totalDiscountCents)} off`,
    `exclusive VIP20 against SAVE10, TAKE15, FREESHIP on 3 sneakers: ${r.exclusive.chosen.codes.join(' + ')} = ${usd(r.exclusive.chosen.totalDiscountCents)} off`,
    `order to NY: subtotal ${usd(r.order.subtotalCents)}, item discounts ${usd(r.order.itemDiscountCents)}, order discount ${usd(r.order.orderDiscountCents)}, shipping ${usd(r.order.shippingCents)}, tax ${usd(r.order.taxCents)}, total ${usd(r.order.totalCents)}`,
    `10% off (${usd(r.taxAllocation.orderDiscountCents)}) spread over 3 lines: largest remainder allocates ${usd(r.taxAllocation.exact.allocated)}, floor allocates ${usd(r.taxAllocation.floor.allocated)} (${r.taxAllocation.floor.lostCents} cents vanish)`,
    ...r.perUserLimit.map((x) => `WELCOME5 (once per user) in two checkouts at once, ${x.promoAtomic ? 'atomic hold         ' : 'check then increment'}: ${x.ordersWithWelcome5} orders got it, ${x.refusedAtPay} refused, uses recorded ${x.uses}`),
  ]],
  ['3. The checkout saga, one piece missing at a time', 'checkout', (r) => [
    ...r.retriedSubmit.map((x) => `idempotency ${on(x.idempotency)}: retried pay -> ${x.retryAnswer}; double click -> ${x.doubleClickAnswers.join(' + ')}; ${x.ordersFor2Buyers} orders for 2 buyers`),
    ...r.oversell.map((x) => `5 shoppers, 2 lamps, ${x.inventoryMode === 'naive' ? 'check then decrement' : 'atomic holds        '}: ${x.startsAccepted} starts accepted, ${x.orders} orders, oversold ${x.oversold}, counter says ${x.counterSays} left`),
    ...r.abandonedReservations.map((x) => `8 shoppers hold all 80 sneakers and leave, TTL ${x.ttlMin === null ? 'none  ' : `${x.ttlMin} min`}: after 20 min ${x.after20MinAvailable} available, next shopper ${x.nextShopper}`),
    ...r.crashAfterAuthorize.map((x) => `orchestrator dies after authorize, compensation ${on(x.compensate)}: client saw ${x.clientSaw}, saga ${x.sagaState}, open authorizations ${x.openAuths}, caps still held ${x.heldCaps}`),
    ...r.orderEvent.map((x) => `order service dies after the order write, outbox ${on(x.outbox)}: events published ${x.eventsPublished}, shipped ${x.shipped}, captured ${x.captured}, open authorizations ${x.openAuths}`),
    `split shipment, 6 lamps + 2 socks to NY express: ${r.splitShipment.shipments.map((s) => `${s.wh} (${items(s.lines)}) ${usd(s.amountCents)} in ${s.etaDays} d`).join(' + ')}; captured ${usd(r.splitShipment.capturedCents)} of ${usd(r.splitShipment.authorizedCents)} in ${r.splitShipment.captures.length} captures`,
  ]],
  ['4. Payment processors', 'payments', (r) => [
    ...r.authorize.map((x) => `${x.case.padEnd(64)} ${x.result.padEnd(16)} ${String(x.ms).padStart(5)} ms, holds left ${x.openHolds} (${usd(x.heldCents)})`),
    ...r.breaker.map((x) => `A fails every call, breaker ${on(x.breaker)}: ${x.callsToA} of 40 authorizations tried A first, last ten took ${x.lastTenAvgMs} ms`),
  ]],
  ['5. Partitioning, rebalancing, read-your-writes', 'partitioning', (r) => [
    `keys: ${Object.entries(r.keys).map(([k, v]) => `${k} ${v}`).join('; ')}`,
    `8 -> 9 partitions, ${n(r.addNinthPartition.carts)} carts: ring moves ${r.addNinthPartition.ringMovedPct}%, hash mod N ${r.addNinthPartition.moduloMovedPct}%`,
    ...r.rebalance.map((x) => `rebalance ${x.copy ? 'with copy   ' : 'without copy'}: ${x.movedPct}% of keys moved, ${x.foundPct}% of carts still found`),
    `${n(r.ordersSpread.orders)} orders by order id on ${r.ordersSpread.partitions} partitions: busiest ${r.ordersSpread.maxOverMean}x the mean`,
    `hot SKU: one key on ${r.hotSku.oneKey.partitionsUsed} partition, ${r.hotSku.buckets.buckets} buckets on ${r.hotSku.buckets.partitionsUsed} partitions`,
    `"my orders" right after paying: ${r.readYourWrites.rightAfter.sees} orders (index); with X-Last-Order-Id ${r.readYourWrites.rightAfterWithLastOrderId.sees} (${r.readYourWrites.rightAfterWithLastOrderId.source}); 1 s later ${r.readYourWrites.oneSecondLater.sees} (index)`,
  ]],
  ['6. Flash sale, naive design at a tenth of the size', 'flash_naive', (r) => r.rows.map((x) => `${x.config.padEnd(48)} ${n(x.unitsSold)} sold of ${n(r.units)} (oversold ${n(x.oversold)}), checkout p99 ${x.checkoutP99Ms} ms, bots got ${x.botSharePct}%`)],
  ['7. Capacity plan', 'capacity', (r) => r.rows.map((x) => `${String(x.scale).padStart(3)}x: ${n(x.ordersPerDay)} orders/day, peak ${n(x.peakOrdersPerSec)} orders/s, ${n(x.storeOpsPerSec)} store ops/s on ${x.storePartitions} partitions, ${x.checkoutInstances} instances, ${n(x.paymentTps)} payment TPS over ${x.paymentAccounts} accounts, orders ${n(x.orderStorageGBPerYear)} GB/year, flash: ${n(x.flashHotOpsPerSec)} hot-SKU ops/s -> ${x.flashBucketsNoRoom} buckets (or ${x.flashBucketsWithRoom} behind a waiting room)`)],
];

for (const [title, name, show] of sections) {
  console.log(`\n${title}`);
  for (const line of show(await SCENARIOS[name]())) console.log(`  ${line}`);
}
