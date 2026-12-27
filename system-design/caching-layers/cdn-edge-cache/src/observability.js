/**
 * Metrics of the CDN for `GET /metrics`. Every cache node keeps plain
 * counters in `node.stats` (cheap enough for the simulation's hundreds of
 * thousands of requests); at scrape time they are copied into Prometheus
 * series labelled by tier (edge, shield) and node, so one scrape shows hit,
 * miss and stale counts per tier. Labels come from fixed sets (tier, node,
 * result), never from a URL, so the number of series stays bounded.
 * @module observability
 *
 * @author Animesh Kumar Dubey
 */

import { RESULTS } from './edge.js';

/**
 * @param {import('./metrics.js').Registry} registry
 * @param {{nodes: () => object[], origin?: object, pops?: () => object[]}} o
 */
export function registerCdnMetrics(registry, { nodes, origin = null, pops = () => [] }) {
  const m = {
    requests: registry.counter('cdn_requests_total', 'Requests answered by a cache node, by tier, node and result (hit, stale, collapsed, revalidated, miss, pass, error, synthetic).'),
    stale: registry.counter('cdn_stale_served_total', 'Stale answers by reason (while_revalidate, if_error).'),
    upstream: registry.counter('cdn_upstream_requests_total', 'Requests a node sent upstream, by outcome (sent, error, not_modified, fallback).'),
    refreshes: registry.counter('cdn_background_refreshes_total', 'Background revalidations started by stale-while-revalidate.'),
    clientNotModified: registry.counter('cdn_client_not_modified_total', 'Answers turned into 304 because the client already had the ETag.'),
    bytesServed: registry.counter('cdn_bytes_served_total', 'Body bytes sent to the caller of the node.'),
    bytesUpstream: registry.counter('cdn_upstream_bytes_total', 'Body bytes received from upstream.'),
    purged: registry.counter('cdn_purged_objects_total', 'Objects removed (hard) or marked stale (soft) by purges.'),
    evictions: registry.counter('cdn_evictions_total', 'Objects evicted by the byte LRU to make room.'),
    cacheBytes: registry.gauge('cdn_cache_bytes', 'Bytes held by the node.'),
    cacheObjects: registry.gauge('cdn_cache_objects', 'Objects (variants) held by the node.'),
    popServed: registry.counter('cdn_pop_routed_total', 'Requests the PoP load balancer routed to each server (consistent hashing).'),
    originRequests: registry.counter('origin_requests_total', 'Requests that reached the origin, by result.'),
    originInflight: registry.gauge('origin_inflight', 'Origin requests being served.'),
    originUp: registry.gauge('origin_up', '1 when the origin is answering, 0 during an injected outage.'),
    latency: registry.histogram('cdn_request_duration_seconds', 'Time to answer a client at the edge, by cache result.', { buckets: [0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5] }),
    http: registry.counter('http_requests_total', 'HTTP requests at the front of a tier, by tier, route (content, health, metrics, admin) and status.'),
  };
  registry.onCollect(() => {
    for (const n of nodes()) {
      const l = { tier: n.tier, node: n.name };
      const s = n.stats;
      for (const r of RESULTS) if (s[r] > 0 || r === 'hit' || r === 'miss' || r === 'stale') m.requests.sync({ ...l, result: r }, s[r]);
      m.stale.sync({ ...l, reason: 'while_revalidate' }, s.staleWhileRevalidate);
      m.stale.sync({ ...l, reason: 'if_error' }, s.staleIfError);
      m.upstream.sync({ ...l, outcome: 'sent' }, s.upstreamRequests);
      m.upstream.sync({ ...l, outcome: 'error' }, s.upstreamErrors);
      m.upstream.sync({ ...l, outcome: 'not_modified' }, s.upstreamNotModified);
      m.upstream.sync({ ...l, outcome: 'fallback' }, s.fallbackUsed);
      m.refreshes.sync(l, s.backgroundRefreshes);
      m.clientNotModified.sync(l, s.clientNotModified);
      m.bytesServed.sync(l, s.bytesServed);
      m.bytesUpstream.sync(l, s.bytesFromUpstream);
      m.purged.sync({ ...l, kind: 'hard' }, s.purged);
      m.purged.sync({ ...l, kind: 'soft' }, s.softPurged);
      const u = n.usage();
      m.evictions.sync(l, u.evictions);
      m.cacheBytes.set(l, u.bytes);
      m.cacheObjects.set(l, u.objects);
    }
    for (const p of pops()) for (const [node, count] of p.served) m.popServed.sync({ pop: p.id, node }, count);
    if (origin) {
      const s = origin.stats;
      for (const r of ['ok', 'notModified', 'notFound', 'forbidden', 'overloaded', 'unavailable']) m.originRequests.sync({ result: r.replace(/[A-Z]/g, (c) => '_' + c.toLowerCase()) }, s[r]);
      m.originInflight.set({}, origin.active);
      m.originUp.set({}, origin.down ? 0 : 1);
    }
  });
  return m;
}
