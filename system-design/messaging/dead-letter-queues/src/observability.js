/**
 * Metrics of the pipeline for `GET /metrics`.
 *
 * Components keep plain counters; at scrape time they are copied into
 * Prometheus series (cheap enough for the simulation's hundreds of
 * thousands of messages). Labels come from fixed sets (topic, tier, kind,
 * error class, breaker, outcome), never from an order id or a DLQ id, so
 * the number of series stays bounded. The error class label is bounded by
 * the code: only the classes the processor can throw appear.
 *
 * The three numbers an on-call engineer looks at first are here:
 * `dlq_depth`, `dlq_oldest_message_age_seconds` and
 * `redrive_replays_per_second`.
 * @module observability
 *
 * Author: Animesh Kumar Dubey
 */

import { STATE_CODE } from './breaker.js';
import { errorClass } from './errors.js';

const E2E_BUCKETS = [0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 300, 900];
const CALL_BUCKETS = [0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5];

/**
 * Creates the metric objects.
 * @param {import('./metrics.js').Registry} registry
 */
export function createMetrics(registry) {
  return {
    published: registry.counter('messages_published_total', 'Records appended to a topic, by topic.'),
    terminal: registry.counter('messages_terminal_total', 'Messages that reached an end, by outcome (done, rejected, dlq) and where (orders, retry.5s, retry.1m, retry.10m, redrive, parking).'),
    retries: registry.counter('retries_scheduled_total', 'Records moved to a retry tier, by tier.'),
    inPlaceRetries: registry.counter('in_place_retries_total', 'Retries done in place (the in-place strategy only).'),
    deadLettered: registry.counter('dlq_dead_lettered_total', 'Entries written to the DLQ, by kind and error class.'),
    depth: registry.gauge('dlq_depth', 'Open DLQ entries (not replayed, discarded, evicted or expired).'),
    depthByKind: registry.gauge('dlq_depth_by_kind', 'Open DLQ entries, by kind.'),
    oldest: registry.gauge('dlq_oldest_message_age_seconds', 'Age of the oldest open DLQ entry (0 when empty).'),
    evicted: registry.counter('dlq_evicted_total', 'Entries dropped because the DLQ hit maxEntries (data loss: alert on any).'),
    expired: registry.counter('dlq_expired_total', 'Entries dropped by the retention limit.'),
    reopened: registry.counter('dlq_reopened_total', 'Replays that failed and reopened their DLQ entry.'),
    discarded: registry.counter('dlq_discarded_total', 'Entries an operator or a redrive dedupe discarded.'),
    replayed: registry.counter('redrive_replayed_total', 'Messages a redrive job published back to orders.redrive.'),
    replaySucceeded: registry.counter('redrive_succeeded_total', 'Replays the processor completed (entry marked replayed).'),
    replayRate: registry.gauge('redrive_replays_per_second', 'Replays published per second over the last 10 s, all jobs.'),
    replayLimit: registry.gauge('redrive_rate_limit_per_second', 'Sum of the rate limits of the running redrive jobs (-1 when one is unlimited).'),
    jobs: registry.gauge('redrive_jobs_running', 'Redrive jobs still reading the DLQ.'),
    parked: registry.gauge('parked_messages', 'Records waiting in the parking lot behind a held key.'),
    held: registry.gauge('held_keys', 'Keys whose head message is in a retry tier or the DLQ.'),
    lag: registry.gauge('consumer_lag_messages', 'Records appended but not committed, by topic.'),
    breaker: registry.gauge('breaker_state', 'Breaker state: 0 closed, 1 open, 2 half open.'),
    breakerOpened: registry.counter('breaker_opened_total', 'Times a breaker opened.'),
    paused: registry.gauge('consumer_paused', '1 when an operator paused consumption.'),
    alert: registry.gauge('dlq_storm_alert_firing', '1 while the DLQ rate is above its limit.'),
    ratio: registry.gauge('dlq_rate_ratio', 'Share of terminal outcomes that went to the DLQ over the alert window.'),
    baseline: registry.gauge('dlq_rate_baseline', 'Learned normal DLQ ratio (moving average of quiet windows).'),
    calls: registry.counter('downstream_calls_total', 'Calls to the fulfilment service, by result.'),
    duplicates: registry.counter('duplicates_absorbed_total', 'Calls the downstream recognised by idempotency key and did not apply again.'),
    timeouts: registry.counter('downstream_timeouts_total', 'Calls the processor gave up on (the effect may still happen).'),
    e2e: registry.histogram('message_end_to_end_seconds', 'Publish to terminal outcome, by outcome.', { buckets: E2E_BUCKETS }),
    callLatency: registry.histogram('downstream_call_seconds', 'Duration of one downstream call (timeouts included).', { buckets: CALL_BUCKETS }),
    http: registry.counter('http_requests_total', 'HTTP requests by route and status.'),
    httpLatency: registry.histogram('http_request_duration_seconds', 'HTTP latency by route.'),
  };
}

/**
 * Wires the metrics to one pipeline: live histograms through its hooks,
 * everything else copied at scrape time.
 * @param {import('./metrics.js').Registry} registry
 * @param {ReturnType<typeof createMetrics>} m
 * @param {import('./pipeline.js').Pipeline} p
 */
export function attachPipeline(registry, m, p) {
  const prevTerminal = p.onTerminal;
  p.onTerminal = (rec, outcome, kind, where, err) => {
    prevTerminal(rec, outcome, kind, where, err);
    m.terminal.inc({ outcome, where });
    if (outcome === 'dlq') m.deadLettered.inc({ kind, error_class: errorClass(err) });
    const at = rec.headers?.['published-at'];
    if (typeof at === 'number') m.e2e.observe({ outcome }, Math.max(0, p.clock.now() - at) / 1000);
  };
  const prevCall = p.onCall;
  p.onCall = (rec, ms) => {
    prevCall(rec, ms);
    m.callLatency.observe({}, ms / 1000);
  };
  registry.onCollect(() => {
    for (const topic of p.broker.topics.keys()) m.published.sync({ topic }, p.broker.size(topic));
    for (const [tier, n] of Object.entries(p.stats.retried)) m.retries.sync({ tier }, n);
    m.inPlaceRetries.sync({}, p.stats.inPlaceRetries);
    const d = p.dlq;
    m.depth.set({}, d.depth);
    const byKind = { poison: 0, transient: 0, unknown: 0 };
    for (const e of d.open.values()) byKind[e.error.kind] = (byKind[e.error.kind] ?? 0) + 1;
    for (const [kind, n] of Object.entries(byKind)) m.depthByKind.set({ kind }, n);
    m.oldest.set({}, d.oldestAgeMs() / 1000);
    m.evicted.sync({}, d.stats.evicted);
    m.expired.sync({}, d.stats.expired);
    m.reopened.sync({}, d.stats.reopened);
    m.discarded.sync({}, d.stats.discarded);
    m.replaySucceeded.sync({}, d.stats.replayed);
    let replayed = 0;
    let rate = 0;
    let limit = 0;
    let running = 0;
    for (const j of p.jobs.values()) {
      replayed += j.stats.replayed;
      rate += j.replaysPerSec();
      if (j.state === 'running') {
        running++;
        limit = limit < 0 || j.ratePerSec === Infinity ? -1 : limit + j.ratePerSec;
      }
    }
    m.replayed.sync({}, replayed);
    m.replayRate.set({}, rate);
    m.replayLimit.set({}, limit);
    m.jobs.set({}, running);
    m.parked.set({}, p.parkedNow);
    m.held.set({}, p.heldKeys);
    for (const [topic, n] of Object.entries(p.lag())) m.lag.set({ topic }, n);
    for (const b of p.breakers) {
      m.breaker.set({ breaker: b.name }, STATE_CODE[b.state]);
      m.breakerOpened.sync({ breaker: b.name }, b.stats.opened);
    }
    m.paused.set({}, p.manualPause ? 1 : 0);
    if (p.stormAlert) {
      m.alert.set({}, p.stormAlert.firing() ? 1 : 0);
      m.ratio.set({}, p.stormAlert.window().ratio);
      m.baseline.set({}, p.stormAlert.baseline);
    }
    const s = p.downstream.stats;
    for (const result of ['ok', 'unavailable', 'overloaded', 'business']) m.calls.sync({ result }, s[result]);
    m.duplicates.sync({}, s.duplicates);
    m.timeouts.sync({}, p.stats.timeouts);
  });
}
