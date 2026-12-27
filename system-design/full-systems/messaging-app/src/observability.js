/**
 * Metrics of the messenger for `GET /metrics`.
 *
 * Components keep plain counters; at scrape time they are copied into
 * Prometheus series. Labels come from fixed sets (route, status, gateway,
 * shard, entry type, receipt status), never from a user, device or
 * conversation id, so the number of series stays bounded however many
 * users there are. Nothing here can carry message content.
 *
 * The numbers an on-call engineer looks at first:
 *   message_delivery_seconds   server accept to device ack (p50 / p95 / p99), with
 *                              online="true" for devices connected at accept: a phone that
 *                              was off for hours says nothing about the service
 *   inbox_entries              undelivered copies waiting (and by shard)
 *   gateway_connections        per gateway (a drop to 0 is a crash)
 *   push_wakeups_total         how many devices had to be woken
 *   prekey_fallback_total      bundles served without a one-time pre-key
 * @module observability
 *
 * Author: Animesh Kumar Dubey
 */

const DELIVERY_BUCKETS = [0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 300, 3600, 86400];

/** @param {import('./metrics.js').Registry} registry */
export function createMetrics(registry) {
  return {
    accepted: registry.counter('messages_accepted_total', 'Messages the server sequenced and stored.'),
    deduped: registry.counter('messages_deduped_total', 'Sends recognised by (sender device, client message id) and not stored again.'),
    stale: registry.counter('send_device_mismatch_total', 'Sends refused with 409 because the sender encrypted for an outdated device list.'),
    written: registry.counter('inbox_entries_written_total', 'Inbox entries written (one per recipient device), by type.'),
    acked: registry.counter('inbox_entries_acked_total', 'Inbox entries acknowledged and deleted.'),
    expired: registry.counter('inbox_entries_expired_total', 'Inbox entries dropped by their TTL before any ack.'),
    depth: registry.gauge('inbox_entries', 'Inbox entries waiting for a device.'),
    depthByShard: registry.gauge('inbox_entries_by_shard', 'Inbox entries waiting, by inbox shard.'),
    bodyBytes: registry.gauge('inbox_body_bytes', 'Ciphertext bytes held for undelivered entries.'),
    live: registry.counter('deliveries_live_total', 'Entries announced to a live connection at once.'),
    wakes: registry.counter('push_wakeups_total', 'Content-free push wake-ups sent.'),
    wakesCoalesced: registry.counter('push_wakeups_coalesced_total', 'Wake-ups not sent because one was already pending for the device.'),
    receipts: registry.counter('receipts_routed_total', 'Receipt entries written to sender devices.'),
    connections: registry.gauge('gateway_connections', 'Live connections, by gateway.'),
    gatewayUp: registry.gauge('gateway_up', '1 when the gateway is alive.'),
    handshakesRejected: registry.counter('gateway_handshakes_rejected_total', 'Connections refused because the gateway was over its handshake budget, by gateway.'),
    registry: registry.gauge('connection_registry_entries', 'Devices with a registered connection.'),
    staleIgnored: registry.counter('registry_stale_unregister_total', 'Disconnects ignored because a newer connection of the device exists (fencing).'),
    bundles: registry.counter('prekey_bundles_served_total', 'Pre-key bundles handed out.'),
    fallback: registry.counter('prekey_fallback_total', 'Bundles served without a one-time pre-key (stock empty).'),
    devices: registry.gauge('devices_registered', 'Active devices.'),
    mediaBytes: registry.gauge('media_bytes_stored', 'Encrypted media bytes held.'),
    uploadBytes: registry.counter('message_upload_bytes_total', 'Ciphertext bytes received in sends.'),
    delivery: registry.histogram('message_delivery_seconds', 'Server accept to device acknowledgement, per device copy, by whether the device was connected at accept.', { buckets: DELIVERY_BUCKETS }),
    http: registry.counter('http_requests_total', 'HTTP requests by route and status.'),
    httpLatency: registry.histogram('http_request_duration_seconds', 'HTTP latency by route (long polls excluded).'),
  };
}

/**
 * Wires the metrics to one server: the delivery histogram through a hook,
 * everything else copied at scrape time.
 * @param {import('./metrics.js').Registry} registry
 * @param {ReturnType<typeof createMetrics>} m
 * @param {import('./service.js').MessengerServer} s
 */
export function attachServer(registry, m, s) {
  const prev = s.onAcked;
  s.onAcked = (e, now) => {
    prev?.(e, now);
    if (e.type === 'message') m.delivery.observe({ online: String(e.online === true) }, Math.max(0, now - e.serverTs) / 1000);
  };
  const byType = { message: 0, system: 0, receipt: 0, history: 0 };
  const prevWrite = s.inbox.append.bind(s.inbox);
  s.inbox.append = (entry) => {
    byType[entry.type] = (byType[entry.type] ?? 0) + 1;
    return prevWrite(entry);
  };
  registry.onCollect(() => {
    m.accepted.sync({}, s.stats.accepted);
    m.deduped.sync({}, s.stats.deduped);
    m.stale.sync({}, s.stats.rejected409);
    for (const [type, n] of Object.entries(byType)) m.written.sync({ type }, n);
    m.acked.sync({}, s.inbox.stats.acked);
    m.expired.sync({}, s.inbox.stats.expired);
    m.depth.set({}, s.inbox.stats.depth);
    for (const [shard, n] of Object.entries(s.inbox.depthByShard())) m.depthByShard.set({ shard }, n);
    m.bodyBytes.set({}, s.inbox.stats.bodyBytes);
    m.live.sync({}, s.stats.pushedLive);
    m.wakes.sync({}, s.push.stats.sent);
    m.wakesCoalesced.sync({}, s.push.stats.coalesced);
    m.receipts.sync({}, s.stats.receiptsRouted);
    for (const g of s.gateways.gateways.values()) {
      m.connections.set({ gateway: g.id }, g.connections.size);
      m.gatewayUp.set({ gateway: g.id }, g.alive ? 1 : 0);
      m.handshakesRejected.sync({ gateway: g.id }, g.stats.rejected);
    }
    m.registry.set({}, s.gateways.registry.size);
    m.staleIgnored.sync({}, s.gateways.registry.stats.staleIgnored);
    m.bundles.sync({}, s.directory.stats.bundlesServed);
    m.fallback.sync({}, s.directory.stats.prekeyFallback);
    let active = 0;
    for (const u of s.directory.users.values()) active += u.active.size;
    m.devices.set({}, active);
    m.mediaBytes.set({}, s.media.stats.bytes);
    m.uploadBytes.sync({}, s.stats.uploadBytes);
  });
}
