/**
 * Metrics of the HTTP service for `GET /metrics`.
 *
 * The services keep plain counters; at scrape time they are copied into
 * Prometheus series. Labels come from fixed sets (route, status, step,
 * funnel stage, compensation action, processor), never from a user, an
 * order id or a sku, so the number of series stays bounded.
 *
 * What on-call looks at first for checkout:
 * - the conversion funnel (`checkout_funnel_total`): a drop between two
 *   stages points at the step that broke;
 * - `checkout_step_duration_seconds` by step: which dependency is slow;
 * - `checkout_compensations_total`, `payment_fallbacks_total`,
 *   `payment_status_queries_total`: a processor in trouble;
 * - `reservation_expiries_total`: holds that ran out (abandonment, or a
 *   payment step that is too slow);
 * - the invariants, which must stay 0: `inventory_oversold_units`,
 *   `orders_shipped_twice_total`, and `outbox_pending_events` not growing.
 * @module observability
 *
 * Author: Animesh Kumar Dubey
 */

const HTTP_BUCKETS = [0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5];

/**
 * Creates the metric objects and registers the checkout step histogram.
 * @param {import('./metrics.js').Registry} registry
 * @param {object} shop see shop.js
 */
export function createMetrics(registry, shop) {
  registry.register(shop.checkout.steps);
  return {
    requests: registry.counter('http_requests_total', 'HTTP requests, by route and status.'),
    latency: registry.histogram('http_request_duration_seconds', 'HTTP request latency, by route.', { buckets: HTTP_BUCKETS }),
    funnel: registry.counter('checkout_funnel_total', 'Conversion funnel: items added to carts, checkouts started, validated, stock reserved, payment started, authorized, ordered.'),
    results: registry.counter('checkout_results_total', 'Checkout start and pay answers, by result (started, ordered, replayed or the error code).'),
    expiries: registry.counter('reservation_expiries_total', 'Checkouts whose stock reservation ran out before payment.'),
    holdsExpired: registry.counter('inventory_holds_expired_total', 'Stock holds returned to their bucket by the TTL.'),
    compensations: registry.counter('checkout_compensations_total', 'Compensating actions run by the saga, by action.'),
    replays: registry.counter('checkout_idempotent_replays_total', 'Requests answered from the saga log because their Idempotency-Key was seen before.'),
    recovered: registry.counter('checkout_recovered_total', 'Sagas finished by the recovery job after the orchestrator stopped mid-payment.'),
    payments: registry.counter('payment_operations_total', 'Calls to the payment processors, by processor and result.'),
    statusQueries: registry.counter('payment_status_queries_total', 'Status queries after a payment timeout (instead of a blind retry).'),
    fallbacks: registry.counter('payment_fallbacks_total', 'Authorizations moved to the second processor.'),
    openAuths: registry.gauge('payment_open_authorizations', 'Authorizations neither captured nor voided (orders waiting to ship, or a leak if it only grows).'),
    oversold: registry.gauge('inventory_oversold_units', 'Units sold beyond the stock. Must be 0.'),
    held: registry.gauge('inventory_held_units', 'Units held by checkouts in progress.'),
    outboxPending: registry.gauge('outbox_pending_events', 'Events written with their order and not yet published.'),
    published: registry.counter('events_published_total', 'Events published by the outbox relay.'),
    duplicates: registry.counter('events_duplicate_deliveries_total', 'Deliveries the inbox dropped as duplicates.'),
    shippedTwice: registry.counter('orders_shipped_twice_total', 'Shipments created twice for the same order. Must be 0.'),
    abandoned: registry.counter('carts_abandoned_total', 'CartAbandoned events (carts with items left idle).'),
    degraded: registry.gauge('degradation_level', '1 while recommendations are switched off to protect checkout.'),
    recs: registry.counter('recommendations_total', 'Recommendation requests, by result (served, degraded, shed).'),
    storeOps: registry.counter('store_operations_total', 'Operations per store, by store.'),
    storeRejected: registry.counter('store_rejected_total', 'Operations a partition refused (queue too long), by store.'),
    hottestPartition: registry.gauge('store_hottest_partition_share', 'Share of a store\'s operations on its busiest partition (a hot key shows here).'),
  };
}

/**
 * Copies the services' counters into the metrics at every scrape.
 * @param {import('./metrics.js').Registry} registry
 * @param {ReturnType<typeof createMetrics>} m
 * @param {object} shop
 */
export function attachShop(registry, m, shop) {
  registry.onCollect(() => {
    const c = shop.checkout;
    const f = c.funnel;
    const stages = { cart: shop.carts.stats.adds, started: f.started, validated: f.validated, reserved: f.reserved, pay_started: f.payStarted, authorized: f.authorized, ordered: f.ordered };
    for (const [stage, n] of Object.entries(stages)) m.funnel.sync({ stage }, n);
    for (const [result, n] of Object.entries(c.results)) m.results.sync({ result }, n);
    m.expiries.sync({}, c.stats.expiredSagas);
    m.holdsExpired.sync({}, shop.inventory.stats.expired);
    for (const [action, n] of Object.entries(c.compensations)) m.compensations.sync({ action }, n);
    m.replays.sync({}, c.stats.replays);
    m.recovered.sync({}, c.stats.recovered);
    for (const p of shop.providers) {
      for (const result of ['authorized', 'declined', 'captures', 'voids', 'errors', 'lostResponses', 'lostRequests']) m.payments.sync({ provider: p.name, result }, p.stats[result]);
    }
    const g = shop.payments.stats;
    m.statusQueries.sync({}, g.statusQueries);
    m.fallbacks.sync({}, g.fallbacks);
    const audit = shop.audit();
    m.openAuths.set({}, audit.openAuths);
    m.oversold.set({}, audit.oversold);
    m.held.set({}, audit.heldUnits);
    m.outboxPending.set({}, audit.outboxPending);
    m.published.sync({}, shop.relay.stats.published);
    m.duplicates.sync({}, shop.orders.inbox.duplicates + shop.fulfilment.inbox.duplicates);
    m.shippedTwice.sync({}, audit.shippedTwice);
    m.abandoned.sync({}, shop.carts.stats.abandoned);
    m.degraded.set({}, shop.degrader.level ? 1 : 0);
    const d = shop.degrader.stats;
    m.recs.sync({ result: 'served' }, d.recsServed);
    m.recs.sync({ result: 'degraded' }, d.recsDegraded);
    m.recs.sync({ result: 'shed' }, d.recsShed);
    for (const [name, s] of Object.entries(shop.stores)) {
      const parts = s.partitionStats();
      const ops = parts.reduce((t, p) => t + p.ops, 0);
      m.storeOps.sync({ store: name }, ops);
      m.storeRejected.sync({ store: name }, s.rejected);
      m.hottestPartition.set({ store: name }, ops ? Math.max(...parts.map((p) => p.ops)) / ops : 0);
    }
  });
}
