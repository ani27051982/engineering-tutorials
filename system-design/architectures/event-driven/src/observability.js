/**
 * Metrics of the event-driven system for `GET /metrics`.
 *
 * Components keep plain counters (cheap enough for the simulation's
 * hundreds of thousands of events); at scrape time they are copied into
 * Prometheus series. Labels come from fixed sets (topic, consumer group,
 * service, outcome), never from an order id, so the number of series stays
 * bounded. Two histograms are observed live: read-model lag (publish to
 * visible in GET /orders/{id}) and the whole flow (OrderPlaced to a
 * terminal status, as the read model sees it).
 * @module observability
 *
 * @author Animesh Kumar Dubey
 */

import { COMMAND_TOPICS, EVENT_TOPICS } from './events.js';

const LAG_BUCKETS = [0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60];

/**
 * Creates the metric objects. Call before the system exists, so its
 * `onViewApplied` hook can be given to createSystem.
 * @param {import('./metrics.js').Registry} registry
 */
export function createMetrics(registry) {
  const m = {
    published: registry.counter('events_published_total', 'Records appended to a topic (duplicates from producer retries included).'),
    bytes: registry.counter('event_bytes_total', 'Bytes of event JSON appended, by topic.'),
    handled: registry.counter('consumer_records_handled_total', 'Records a consumer group handled (acted on or skipped), by group.'),
    retries: registry.counter('consumer_retries_total', 'Records retried after an error, by group.'),
    deadLettered: registry.counter('consumer_dead_lettered_total', 'Records sent to a dead-letter topic after maxAttempts, by group.'),
    lag: registry.gauge('consumer_lag_events', 'Records appended but not committed, by group.'),
    members: registry.gauge('consumer_group_members', 'Live members of each consumer group.'),
    rebalances: registry.counter('consumer_rebalances_total', 'Rebalances of each consumer group.'),
    fenced: registry.counter('consumer_commits_fenced_total', 'Commits refused because they came from an older generation.'),
    duplicates: registry.counter('duplicates_absorbed_total', 'Deliveries an idempotent consumer recognised and ignored, by consumer.'),
    parked: registry.counter('read_model_parked_total', 'Events the order view parked because an earlier version had not arrived.'),
    gaps: registry.gauge('read_model_open_gaps', 'Orders in the view waiting for a missing version.'),
    upcasts: registry.counter('schema_upcasts_total', 'Events read by a consumer built for a newer version (upcast), by consumer.'),
    forward: registry.counter('schema_forward_reads_total', 'Events read by a consumer built for an older version, by consumer.'),
    readFailures: registry.counter('schema_read_failures_total', 'Events a consumer could not read with its schema (poison), by consumer.'),
    rejected: registry.counter('producer_rejected_total', 'Events a producer refused to publish because they did not match the registry, by service.'),
    producerDuplicates: registry.counter('producer_duplicates_total', 'Events written twice by a producer retry, by service.'),
    orderApi: registry.counter('order_api_calls_total', 'Call-backs to the order service read API, by result.'),
    replays: registry.counter('idempotency_replays_total', 'POST /orders repeated with an Idempotency-Key and answered with the first order.'),
    pushes: registry.counter('notifications_sent_total', 'Push notifications sent to customers.'),
    dlq: registry.gauge('dlq_depth', 'Records held in all dead-letter topics.'),
    viewLag: registry.histogram('read_model_lag_seconds', 'Time from publish to visible in the order view, by event type.', { buckets: LAG_BUCKETS }),
    flow: registry.histogram('order_flow_duration_seconds', 'OrderPlaced to DELIVERED or CANCELLED, as the order view sees it.', { buckets: LAG_BUCKETS }),
    http: registry.counter('http_requests_total', 'HTTP requests by route and status.'),
    httpLatency: registry.histogram('http_request_duration_seconds', 'HTTP latency by route.'),
    ryow: registry.counter('read_your_writes_total', 'GET /orders/{id} with X-Min-Version, by how it was served (read_model, waited, write_model).'),
  };
  /** The hook for createSystem({ onViewApplied }). */
  m.onViewApplied = (event, lagMs, flowMs) => {
    m.viewLag.observe({ type: event.type }, lagMs / 1000);
    if (flowMs !== null) m.flow.observe({}, flowMs / 1000);
  };
  return m;
}

/**
 * Copies the system's counters into the metrics at every scrape.
 * @param {import('./metrics.js').Registry} registry
 * @param {ReturnType<typeof createMetrics>} m
 * @param {ReturnType<import('./system.js').createSystem>} sys
 */
export function attachSystem(registry, m, sys) {
  registry.onCollect(() => {
    for (const t of [...EVENT_TOPICS, ...(sys.flow === 'orchestration' ? COMMAND_TOPICS : [])]) {
      const s = sys.bus.stats.byTopic[t];
      m.published.sync({ topic: t }, s.records);
      m.bytes.sync({ topic: t }, s.bytes);
    }
    for (const [group, list] of Object.entries(sys.consumers)) {
      const sum = (k) => list.reduce((a, c) => a + c.stats[k], 0);
      m.handled.sync({ group }, sum('handled'));
      m.retries.sync({ group }, sum('retries'));
      m.deadLettered.sync({ group }, sum('deadLettered'));
      const g = sys.groups[group];
      m.lag.set({ group }, g.lag());
      m.members.set({ group }, g.members.size);
      m.rebalances.sync({ group }, g.stats.rebalances);
      m.fenced.sync({ group }, g.stats.fenced);
    }
    for (const [name, svc] of Object.entries(sys.services)) m.duplicates.sync({ consumer: name }, svc.stats.duplicates);
    m.duplicates.sync({ consumer: 'view' }, sys.view.stats.duplicates);
    m.duplicates.sync({ consumer: 'analytics' }, sys.analytics.stats.duplicates);
    m.parked.sync({}, sys.view.stats.parked);
    m.gaps.set({}, sys.view.pending.size);
    for (const [name, r] of Object.entries(sys.readers)) {
      m.upcasts.sync({ consumer: name }, r.stats.upcast);
      m.forward.sync({ consumer: name }, r.stats.forward);
      m.readFailures.sync({ consumer: name }, r.stats.failed);
    }
    for (const [name, p] of Object.entries(sys.producers)) {
      m.rejected.sync({ service: name }, p.stats.rejected);
      m.producerDuplicates.sync({ service: name }, p.stats.duplicates);
    }
    const o = sys.services.order.stats;
    m.orderApi.sync({ result: 'ok' }, o.apiCalls - o.apiFailures);
    m.orderApi.sync({ result: 'unavailable' }, o.apiFailures);
    m.replays.sync({}, o.replays);
    m.pushes.sync({}, sys.services.notification.stats.pushes);
    m.dlq.set({}, sys.dlqCount());
  });
}
