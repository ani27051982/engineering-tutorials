/**
 * The facade's metrics, all labelled by route (a fixed list, never an id)
 * and, where it matters, by backend ('legacy' or 'new'), so one dashboard
 * row per route shows both sides of the migration next to each other.
 * @module observability
 *
 * @author Animesh Kumar Dubey
 */

import { MODES } from './rules.js';
import { ROUTE_NAMES } from './routes.js';

/** Buckets in seconds for latencies inside one data centre: 0.1 ms to 2.5 s. */
export const LATENCY_BUCKETS = [0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5];

/** HTTP status class: '2xx', '4xx', '5xx'. */
export const codeClass = (status) => `${Math.floor(status / 100)}xx`;

/**
 * Registers the facade's metrics.
 * @param {import('./metrics.js').Registry} registry
 */
export function facadeMetrics(registry) {
  return {
    registry,
    requests: registry.counter('facade_requests_total', 'Requests answered, by route, backend that answered and status class.'),
    duration: registry.histogram('facade_backend_duration_seconds', 'Time waiting for the backend, by route and backend.', { buckets: LATENCY_BUCKETS }),
    added: registry.histogram('facade_added_latency_seconds', 'Latency the facade adds on top of the backend, by route.', { buckets: LATENCY_BUCKETS }),
    decisions: registry.counter('facade_decisions_total', 'Routing decisions by route and reason (percent, tenant, not_in_canary, rw_token...).'),
    backendErrors: registry.counter('facade_backend_errors_total', 'Failed backend calls by route, backend and kind (timeout, unavailable, 5xx).'),
    fallbacks: registry.counter('facade_fallbacks_total', 'Reads re-sent to legacy after the new backend failed, by route and reason.'),
    staleReadsPrevented: registry.counter('facade_stale_reads_prevented_total', 'Reads sent to legacy because the new store had not applied the user\'s last write.'),
    shadow: registry.counter('shadow_requests_total', 'Mirrored requests by route and result (match, mismatch, lag, error, dropped, skipped_write).'),
    mismatchRatio: registry.gauge('shadow_mismatch_ratio', 'Mismatches over compared shadow answers, by route.'),
    shadowInFlight: registry.gauge('shadow_inflight', 'Mirrors in flight.'),
    ruleVersion: registry.gauge('facade_rule_version', 'Version of the routing rules in use.'),
    routePercent: registry.gauge('facade_route_percent', 'Canary percentage of users routed to the new backend, by route.'),
    routeMode: registry.gauge('facade_route_mode', '1 for the current mode of each route.'),
    rollbacks: registry.counter('facade_rollbacks_total', 'Rollbacks by scope and reason (manual, burn_rate, shadow_mismatch).'),
  };
}

/**
 * Copies the rule set and the shadow state into gauges at scrape time.
 * @param {ReturnType<typeof facadeMetrics>} m
 * @param {import('./rules.js').RuleStore} rules
 * @param {import('./shadow.js').Shadower} [shadower]
 */
export function collectFacadeGauges(m, rules, shadower) {
  m.registry.onCollect(() => {
    const r = rules.current;
    m.ruleVersion.set({}, r.version);
    for (const route of ROUTE_NAMES) {
      m.routePercent.set({ route }, r.routes[route].mode === 'new' ? 100 : r.routes[route].mode === 'canary' ? r.routes[route].percent : 0);
      for (const mode of MODES) m.routeMode.set({ route, mode }, r.routes[route].mode === mode ? 1 : 0);
      if (shadower) m.mismatchRatio.set({ route }, Math.round(shadower.mismatchRatio(route) * 10_000) / 10_000);
    }
    if (shadower) m.shadowInFlight.set({}, shadower.inFlight);
  });
}
