/**
 * Back-of-the-envelope capacity plan for checkout at 1x, 10x and 100x.
 *
 * Inputs are the assumptions below. The per-checkout costs are planning
 * numbers: what the normal-day simulation measures for the final design,
 * rounded up (see the comments). The per-partition limits are set well
 * under what one node of a key-value store or a payment account can do.
 * @module capacity
 *
 * Author: Animesh Kumar Dubey
 */

export const ASSUMPTIONS = Object.freeze({
  ordersPerDay: 500_000,
  peakFactor: 6, // the busiest hour runs at 6x the daily average
  startsPerOrder: 1.4, // simulation: 8,716 checkouts started for 6,250 orders
  // The simulation spends about 103,000 store operations on those; 6 and 12 plan for 127,000.
  storeOpsPerStart: 6, // cart read, idempotency claim, holds, saga log write
  storeOpsPerOrder: 12, // promo holds, stock commit, order + outbox, index, saga log, cart clear
  eventsPerOrder: 3, // OrderCreated; a full shop also announces the shipment and the capture (this lesson does not)
  cpuMsPerStart: 8, // pricing, promotions (best combination), tax
  cpuMsPerOrder: 6,
  coresPerInstance: 4,
  targetCpu: 0.6,
  zones: 3, // survive losing one zone: run 3/2 of the peak need
  opsPerPartitionPlanned: 5_000, // a partition of a KV store does tens of thousands; plan at a fraction
  paymentTpsPerAccount: 300, // a processor's per-merchant-account rate limit (planning number)
  authsPerOrder: 1.15, // simulation: 1.04 calls per order with retries, status queries and fallbacks
  orderBytes: 2_000, // order + lines + shipments, one replica
  eventBytes: 500,
  sagaBytes: 3_000, // the saga log record (kept 30 days)
  sagaRetentionDays: 30,
  replicas: 3,
  activeCartShare: 4, // carts with items per order of the day (most carts never check out)
  cartBytes: 1_000,
  cartRetentionDays: 30,
  flashUnits: 10_000,
  flashShoppers: 200_000,
  flashArrivalSec: 10, // most of the crowd arrives in the first seconds (simulation: exponential, mean 6 s)
  inventoryOpsPerAttempt: 1.5, // a hold, plus a release or commit for some
  inventoryOpsPerUnit: 3, // hold, commit, and the occasional release or expiry
  bucketOpsPlanned: 2_000, // simulation: one partition serves 4,000 ops/s (0.25 ms each); plan at half
  roomSellOutSec: 60, // with a waiting room: admit at the rate that sells the drop out in a minute
});

const ceil = Math.ceil;
const r1 = (x) => Math.round(x * 10) / 10;

/**
 * The plan for one load multiple.
 * @param {number} scale 1, 10, 100, ...
 * @param {typeof ASSUMPTIONS} [a]
 */
export function plan(scale, a = ASSUMPTIONS) {
  const orders = a.ordersPerDay * scale;
  const peakOrdersPerSec = (orders / 86_400) * a.peakFactor;
  const peakStartsPerSec = peakOrdersPerSec * a.startsPerOrder;
  const storeOpsPerSec = peakStartsPerSec * a.storeOpsPerStart + peakOrdersPerSec * a.storeOpsPerOrder;
  const cpuCoresBusy = (peakStartsPerSec * a.cpuMsPerStart + peakOrdersPerSec * a.cpuMsPerOrder) / 1000;
  const instances = Math.max(a.zones, ceil((cpuCoresBusy / (a.coresPerInstance * a.targetCpu)) * (a.zones / (a.zones - 1))));
  const partitions = Math.max(4, 2 ** ceil(Math.log2(storeOpsPerSec / a.opsPerPartitionPlanned)));
  const paymentTps = peakOrdersPerSec * a.authsPerOrder;
  const paymentAccounts = Math.max(2, ceil(paymentTps / a.paymentTpsPerAccount) + 1); // +1: a second processor or account to fail over to
  const orderGBPerYear = (orders * 365 * (a.orderBytes + a.eventsPerOrder * a.eventBytes) * a.replicas) / 1e9;
  const sagaGB = (orders * a.startsPerOrder * a.sagaRetentionDays * a.sagaBytes * a.replicas) / 1e9;
  const cartGB = (orders * a.activeCartShare * a.cartRetentionDays * a.cartBytes * a.replicas) / 1e9;
  // Without a queue every arriving shopper hits the hot SKU; with one, only
  // the admitted ones do, at the rate that sells the units out.
  const flashOpsNoRoom = ((a.flashShoppers * scale) / a.flashArrivalSec) * a.inventoryOpsPerAttempt;
  const flashOpsRoom = ((a.flashUnits * scale) / a.roomSellOutSec) * a.inventoryOpsPerUnit;
  const buckets = (ops) => Math.max(1, 2 ** ceil(Math.log2(ops / a.bucketOpsPlanned)));
  return {
    scale, ordersPerDay: orders, peakOrdersPerSec: r1(peakOrdersPerSec), peakStartsPerSec: r1(peakStartsPerSec),
    storeOpsPerSec: Math.round(storeOpsPerSec), storePartitions: partitions, checkoutInstances: instances,
    paymentTps: r1(paymentTps), paymentAccounts, eventsPerSec: r1(peakOrdersPerSec * a.eventsPerOrder),
    orderStorageGBPerYear: r1(orderGBPerYear), sagaLogGB: r1(sagaGB), cartStoreGB: r1(cartGB),
    flashUnits: a.flashUnits * scale, flashHotOpsPerSec: Math.round(flashOpsNoRoom), flashBucketsNoRoom: buckets(flashOpsNoRoom),
    flashRoomAdmitPerSec: Math.round((a.flashUnits * scale) / a.roomSellOutSec), flashBucketsWithRoom: buckets(flashOpsRoom),
  };
}

/** The 1x, 10x and 100x rows (README capacity table and capacity.json). */
export function capacityPlan(a = ASSUMPTIONS) {
  return { assumptions: a, rows: [1, 10, 100].map((s) => plan(s, a)) };
}
