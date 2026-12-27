/**
 * Metrics of the HTTP service for `GET /metrics`.
 *
 * The instances keep plain counters; at scrape time they are summed and
 * copied into Prometheus series. Labels come from fixed sets (route,
 * status, instance id, lookup result), never from a session id, a user or
 * a sku, so the number of series stays bounded. Every scale-out makes new
 * instance ids, so the instance label covers the live instances and the last
 * 64 that stopped (their final counts would otherwise be missed when they
 * stop between two scrapes).
 *
 * What an on-call engineer looks at first for a stateless fleet:
 * `session_lookups_total{result="miss"}` (users logged out),
 * `lb_refused_total` and `requests_cut_total` (a deploy that drops
 * requests), `store_errors_total` (the session store as a single point of
 * failure), and `instance_config_version` (config drift).
 * @module observability
 *
 * Author: Animesh Kumar Dubey
 */

const HTTP_BUCKETS = [0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5];

/**
 * Creates the metric objects.
 * @param {import('./metrics.js').Registry} registry
 */
export function createMetrics(registry) {
  return {
    requests: registry.counter('http_requests_total', 'HTTP requests, by route and status.'),
    latency: registry.histogram('http_request_duration_seconds', 'HTTP request latency, by route.', { buckets: HTTP_BUCKETS }),
    perInstance: registry.counter('instance_requests_total', 'Requests an instance handled, by instance.'),
    lookups: registry.counter('session_lookups_total', 'Session checks, by result (hit, miss, revoked, invalid). A miss on a session the client got from us means it was lost.'),
    hops: registry.counter('store_round_trips_total', 'Round trips to the session store (the cost of being stateless).'),
    objectHops: registry.counter('object_store_requests_total', 'Requests to the object store.'),
    storeErrors: registry.counter('store_errors_total', 'Requests answered 503 because the session store did not answer.'),
    failOpen: registry.counter('rate_limit_fail_open_total', 'Requests allowed because the shared rate limiter could not be reached.'),
    limited: registry.counter('rate_limited_total', 'Requests answered 429.'),
    publishFailed: registry.counter('pubsub_publish_failed_total', 'Events lost because the channel was down after the write itself had succeeded.'),
    inflight: registry.gauge('inflight_requests', 'HTTP requests being served right now.'),
    ready: registry.gauge('ready', '1 while this process passes its readiness check, 0 once it is draining.'),
    instances: registry.gauge('instances', 'In-process instances behind the balancer, by state (ready, draining).'),
    refused: registry.counter('lb_refused_total', 'Requests the balancer sent to an instance that no longer accepted them.'),
    cut: registry.counter('requests_cut_total', 'Requests cut because their instance stopped before answering.'),
    drained: registry.counter('instances_drained_total', 'Instances that stopped after a drain.'),
    cron: registry.counter('cron_runs_total', 'Reminder-job runs, by instance (stateful: one per instance per tick).'),
    delivered: registry.counter('notifications_delivered_total', 'Cart events delivered to open client connections.'),
    configVersion: registry.gauge('instance_config_version', 'Config version each instance is running with (drift shows as two values).'),
    storeKeys: registry.gauge('session_store_keys', 'Live keys in the session store, by shard.'),
    storeOps: registry.counter('session_store_ops_total', 'Operations per store shard (a skewed shard is a hot key or a bad partitioning).'),
    hotKey: registry.gauge('session_store_hottest_key_share', 'Share of all store operations that hit the busiest key.'),
  };
}

/**
 * Copies the gateway's and the store's counters into the metrics at
 * every scrape.
 * @param {import('./metrics.js').Registry} registry
 * @param {ReturnType<typeof createMetrics>} m
 * @param {object} gateway (see http.js)
 */
export function attachGateway(registry, m, gateway) {
  registry.onCollect(() => {
    const sums = { hit: 0, miss: 0, revoked: 0, invalid: 0 };
    let storeErrors = 0;
    let failOpen = 0;
    let limited = 0;
    let delivered = 0;
    let publishFailed = 0;
    const totals = gateway.totals;
    for (const k of Object.keys(sums)) sums[k] += totals.sessions[k];
    storeErrors += totals.storeErrors;
    failOpen += totals.rateLimitFailOpen;
    limited += totals.rateLimited;
    delivered += totals.delivered;
    publishFailed += totals.publishFailed;
    for (const [k, v] of Object.entries(sums)) m.lookups.sync({ result: k }, v);
    m.storeErrors.sync({}, storeErrors);
    m.failOpen.sync({}, failOpen);
    m.limited.sync({}, limited);
    m.delivered.sync({}, delivered);
    m.publishFailed.sync({}, publishFailed);
    m.hops.sync({}, gateway.stats.hops);
    m.objectHops.sync({}, gateway.stats.objectHops);
    m.refused.sync({}, gateway.stats.refused);
    m.cut.sync({}, gateway.stats.cut);
    m.drained.sync({}, gateway.stats.drained);
    m.cron.series.clear();
    for (const [id, n] of Object.entries(gateway.stats.cronRuns)) m.cron.sync({ instance: id }, n);
    m.instances.set({ state: 'ready' }, gateway.members.filter((x) => x.ready).length);
    m.instances.set({ state: 'draining' }, gateway.members.filter((x) => !x.ready).length);
    m.configVersion.series.clear();
    m.perInstance.series.clear();
    for (const x of gateway.stopped) m.perInstance.sync({ instance: x.id }, x.served);
    for (const x of gateway.members) {
      m.configVersion.set({ instance: x.id }, x.inst.cfg?.version ?? 0);
      m.perInstance.sync({ instance: x.id }, x.served);
    }
    const store = gateway.shared.store;
    for (const [shard, n] of Object.entries(store.keysPerShard())) m.storeKeys.set({ shard }, n);
    for (const [shard, n] of Object.entries(store.opsPerShard())) m.storeOps.sync({ shard }, n);
    const hot = store.hotKeys(1)[0];
    m.hotKey.set({}, hot ? hot.sharePct / 100 : 0);
  });
}
