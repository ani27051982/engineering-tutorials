/**
 * Back-of-the-envelope capacity plan. 1x is a large national messenger
 * (20 million daily users); 10x is 200 million; 100x is 2 billion, the
 * order of the largest consumer messengers (which publicly report "over
 * 2 billion" users). Every number is an ASSUMPTION written down so it can
 * be argued with; the arithmetic is here so the README, the golden file
 * and the diagram agree.
 * @module capacity
 *
 * Author: Animesh Kumar Dubey
 */

export const ASSUMPTIONS = Object.freeze({
  dailyActiveUsers: 20_000_000,
  devicesPerUser: 1.4,
  messagesPerUserPerDay: 40,
  copiesPerMessage: 6, // recipient devices on average (1:1 to a phone plus linked devices, groups much more)
  receiptsPerCopy: 0.9, // delivered and read receipts, after batching
  dailyPeakFactor: 3, // busiest hour vs the day's average
  newYearFactor: 3, // midnight on New Year's Eve vs a normal daily peak
  envelopeBytes: 300, // ciphertext, headers and routing metadata per copy
  connectedShare: 0.35, // devices holding a connection at the daily peak
  connectionsPerGateway: 500_000,
  bytesPerConnection: 20_000, // socket, TLS state, buffers
  handshakesPerSecPerGateway: 5_000,
  gatewayHeadroom: 1.3,
  offlineCopyShare: 0.3, // copies that wait for a device that is offline
  offlineWaitHours: 3, // mean wait of those copies
  replication: 3,
  mediaShare: 0.1, // messages carrying a photo, video or voice note
  mediaBytes: 150_000,
  mediaKeepDays: 30,
  sequencerSendsPerShard: 20_000, // seq assignments per second per shard (an increment plus a dedupe write)
  inboxWritesPerShard: 50_000, // entry writes per second per inbox shard
  zones: 3,
});

const round = (x, d = 0) => Math.round(x * 10 ** d) / 10 ** d;
const pow2 = (x) => 2 ** Math.ceil(Math.log2(Math.max(1, x)));

/**
 * @param {number} [multiplier] 1, 10 or 100 times the users
 * @param {object} [a] assumptions
 */
export function capacityAt(multiplier = 1, a = ASSUMPTIONS) {
  const users = a.dailyActiveUsers * multiplier;
  const msgsPerDay = users * a.messagesPerUserPerDay;
  const avg = msgsPerDay / 86_400;
  const peak = avg * a.dailyPeakFactor;
  const newYear = peak * a.newYearFactor;
  const writesPerMsg = a.copiesPerMessage * (1 + a.receiptsPerCopy);
  const connections = users * a.devicesPerUser * a.connectedShare;
  const gateways = Math.ceil((connections / a.connectionsPerGateway) * a.gatewayHeadroom);
  const zoneReconnects = connections / a.zones;
  const survivors = gateways - Math.ceil(gateways / a.zones);
  const inboxEntries = avg * a.copiesPerMessage * a.offlineCopyShare * a.offlineWaitHours * 3600;
  const mediaPerDay = msgsPerDay * a.mediaShare * a.mediaBytes;
  return {
    multiplier,
    dailyActiveUsers: users,
    messagesPerDayB: round(msgsPerDay / 1e9, 1),
    avgPerSec: Math.round(avg),
    peakPerSec: Math.round(peak),
    newYearPerSec: Math.round(newYear),
    inboxWritesNewYearPerSec: Math.round(newYear * writesPerMsg),
    connectionsM: round(connections / 1e6, 1),
    gateways,
    gatewayMemoryTB: round((connections * a.bytesPerConnection) / 1e12, 1),
    zoneLossReconnectsM: round(zoneReconnects / 1e6, 1),
    zoneLossMinReconnectSec: Math.round(zoneReconnects / (survivors * a.handshakesPerSecPerGateway)),
    inboxEntriesB: round(inboxEntries / 1e9, 2),
    inboxStorageTB: round((inboxEntries * a.envelopeBytes * a.replication) / 1e12, 1),
    mediaTBPerDay: Math.round(mediaPerDay / 1e12),
    mediaStoredPB: round((mediaPerDay * a.mediaKeepDays * a.replication) / 1e15, 1),
    messageEgressGbpsPeak: round((peak * a.copiesPerMessage * a.envelopeBytes * 8) / 1e9, 1),
    mediaUploadGbpsPeak: round((mediaPerDay / 86_400) * a.dailyPeakFactor * 8 / 1e9, 0),
    sequencerShards: pow2(newYear / a.sequencerSendsPerShard),
    inboxShards: pow2((newYear * writesPerMsg) / a.inboxWritesPerShard),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan(a = ASSUMPTIONS) {
  return { assumptions: { ...a }, at: [1, 10, 100].map((m) => capacityAt(m, a)) };
}
