/**
 * Metrics of the serverless app for `GET /metrics`.
 *
 * Three histograms are observed live from every invocation report: init
 * duration (cold starts only), handler duration, and end-to-end latency
 * (init included, so the cold-start tail shows in p99). Everything else
 * is kept as plain counters in the components and copied into Prometheus
 * series at scrape time. Labels come from fixed sets (function name,
 * outcome, throttle reason, queue), never a request id, so the number of
 * series stays bounded.
 * @module observability
 *
 * @author Animesh Kumar Dubey
 */

const BUCKETS = [0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30];

/**
 * Creates the metric objects; `onReport` is the hook to give the platform.
 * @param {import('./metrics.js').Registry} registry
 */
export function createMetrics(registry) {
  const m = {
    invocations: registry.counter('function_invocations_total', 'Invocations by function and outcome (ok, error, timeout, oom, throttled).'),
    throttles: registry.counter('function_throttles_total', 'Throttled invocations by function and reason (function = reserved cap, account = account limit, burst = scaling rate).'),
    coldStarts: registry.counter('function_cold_starts_total', 'Invocations that created a new instance (init phase ran).'),
    destroyed: registry.counter('function_instances_destroyed_total', 'Instances destroyed, by reason (idle = scaled to zero, timeout, oom, init_error, retired).'),
    instances: registry.gauge('function_instances', 'Live instances by state (init, idle, busy).'),
    concurrency: registry.gauge('function_concurrent_executions', 'Invocations running now (init or handler).'),
    reserved: registry.gauge('function_reserved_concurrency', 'Reserved concurrency (absent when none).'),
    provisioned: registry.gauge('function_provisioned_concurrency', 'Provisioned (pre-initialised) instances configured.'),
    account: registry.gauge('account_concurrent_executions', 'Concurrency units in use across the account (provisioned included).'),
    accountLimit: registry.gauge('account_concurrency_limit', 'The account concurrency limit.'),
    gbSeconds: registry.counter('function_billed_gb_seconds_total', 'Billed GB-seconds (on demand, init included).'),
    initSeconds: registry.histogram('function_init_duration_seconds', 'Init phase of cold starts.', { buckets: BUCKETS }),
    duration: registry.histogram('function_duration_seconds', 'Handler phase (what is billed, waits included).', { buckets: BUCKETS }),
    latency: registry.histogram('function_latency_seconds', 'Arrival to answer: init (if cold) plus handler; the cold-start tail shows here.', { buckets: BUCKETS }),
    asyncEvents: registry.counter('async_events_total', 'Asynchronous invocations by outcome (accepted, succeeded, retried, throttle_retried, dead_lettered).'),
    asyncDepth: registry.gauge('async_queue_depth', 'Asynchronous events accepted and not finished.'),
    dlq: registry.gauge('dlq_depth', 'Messages in each dead-letter queue.'),
    queueSent: registry.counter('queue_messages_sent_total', 'Messages sent to a queue.'),
    queueDeliveries: registry.counter('queue_deliveries_total', 'Deliveries to consumers (redeliveries included).'),
    queueRedeliveries: registry.counter('queue_redeliveries_total', 'Deliveries of a message already delivered (at least once).'),
    queueDepth: registry.gauge('queue_depth', 'Messages not yet deleted.'),
    queueAge: registry.gauge('queue_oldest_message_age_seconds', 'Age of the oldest message not yet deleted (ready, in flight or waiting for a retry).'),
    dbOpen: registry.gauge('db_connections_open', 'Connections open on the database.'),
    dbRefused: registry.counter('db_connections_refused_total', 'Connections the database refused (too many clients).'),
    proxyWaits: registry.counter('db_proxy_borrow_waits_total', 'Invocations that waited for a proxy connection.'),
    proxyTimeouts: registry.counter('db_proxy_borrow_timeouts_total', 'Invocations that gave up waiting for a proxy connection.'),
    charges: registry.counter('payments_charges_total', 'Cards charged.'),
    extraCharges: registry.gauge('payments_extra_charges', 'Charges beyond the first for an order (must be 0).'),
    refunds: registry.counter('payments_refunds_total', 'Charges paid back after a failed checkout.'),
    replays: registry.counter('idempotency_replays_total', 'Deliveries answered from the idempotency store, by kind (stored_result, in_progress, provider_key).'),
    workflows: registry.counter('workflow_executions_total', 'Workflow executions by status.'),
    workflowFailures: registry.counter('workflow_failures_total', 'Failed workflow executions by the state they ended in (RefundOwed = a charge that must be paid back by hand).'),
    transitions: registry.counter('workflow_transitions_total', 'Workflow state transitions (the billing unit of a standard workflow).'),
    http: registry.counter('http_requests_total', 'HTTP requests by route and status.'),
    httpLatency: registry.histogram('http_request_duration_seconds', 'HTTP latency by route.', { buckets: BUCKETS }),
  };
  /** The hook for the platform's `onReport`. */
  m.onReport = (r) => {
    if (r.outcome === 'throttled') return;
    const labels = { function: r.function };
    if (r.coldStart) m.initSeconds.observe(labels, r.initMs / 1000);
    m.duration.observe(labels, r.durationMs / 1000);
    m.latency.observe(labels, r.latencyMs / 1000);
  };
  return m;
}

/**
 * Copies the app's counters into the metrics at every scrape.
 * @param {import('./metrics.js').Registry} registry
 * @param {ReturnType<typeof createMetrics>} m
 * @param {ReturnType<import('./app.js').createApp>} app
 */
export function attachApp(registry, m, app) {
  registry.onCollect(() => {
    const p = app.platform;
    const c = p.concurrency();
    for (const f of p.fns.values()) {
      const s = p.stats(f.name);
      const fl = { function: f.name };
      for (const o of ['ok', 'error', 'timeout', 'oom', 'throttled']) m.invocations.sync({ ...fl, outcome: o }, s[o]);
      for (const [reason, n] of Object.entries(s.throttles)) m.throttles.sync({ ...fl, reason }, n);
      for (const [reason, n] of Object.entries(s.destroyed)) m.destroyed.sync({ ...fl, reason }, n);
      m.coldStarts.sync(fl, s.coldStarts);
      m.gbSeconds.sync(fl, s.gbSeconds);
      const b = c.byFunction[f.name];
      for (const st of ['init', 'idle', 'busy']) m.instances.set({ ...fl, state: st }, b[st]);
      m.concurrency.set(fl, b.running);
      m.provisioned.set(fl, f.provisioned);
      if (f.reserved !== null) m.reserved.set(fl, f.reserved);
      else m.reserved.remove(fl);
    }
    m.account.set({}, c.account);
    m.accountLimit.set({}, c.limit);
    const a = app.invoker.stats;
    m.asyncEvents.sync({ outcome: 'accepted' }, a.accepted);
    m.asyncEvents.sync({ outcome: 'succeeded' }, a.succeeded);
    m.asyncEvents.sync({ outcome: 'retried' }, a.retries);
    m.asyncEvents.sync({ outcome: 'throttle_retried' }, a.throttleRetries);
    m.asyncEvents.sync({ outcome: 'dead_lettered' }, a.deadLettered);
    m.asyncDepth.set({}, app.invoker.depth);
    m.dlq.set({ dlq: app.dlq.name }, app.dlq.size);
    for (const [name, q] of Object.entries(app.queues)) {
      const ql = { queue: name };
      m.queueSent.sync(ql, q.stats.sent);
      m.queueDeliveries.sync(ql, q.stats.deliveries);
      m.queueRedeliveries.sync(ql, q.stats.redeliveries);
      m.queueDepth.set(ql, q.depth);
      m.queueAge.set(ql, q.oldestAgeMs() / 1000);
      m.dlq.set({ dlq: q.dlq.name }, q.dlq.size);
    }
    m.dbOpen.set({}, app.db.inUse);
    m.dbRefused.sync({}, app.db.stats.refused);
    const ds = app.dbStrategy.stats;
    m.proxyWaits.sync({}, ds.waited ?? 0);
    m.proxyTimeouts.sync({}, ds.timeouts ?? 0);
    const pay = app.services.provider;
    m.charges.sync({}, pay.stats.charges);
    m.refunds.sync({}, pay.stats.refunds);
    m.extraCharges.set({}, pay.summary().extraCharges);
    const st = app.services.store.stats;
    m.replays.sync({ kind: 'stored_result' }, st.hits);
    m.replays.sync({ kind: 'in_progress' }, st.inProgress);
    m.replays.sync({ kind: 'provider_key' }, pay.stats.keyReplays);
    const o = app.orchestrator.stats;
    m.workflows.sync({ status: 'started' }, o.started);
    m.workflows.sync({ status: 'succeeded' }, o.succeeded);
    m.workflows.sync({ status: 'failed' }, o.failed);
    for (const [state, n] of Object.entries(o.failedIn)) m.workflowFailures.sync({ state }, n);
    m.transitions.sync({}, o.transitions);
  });
}
