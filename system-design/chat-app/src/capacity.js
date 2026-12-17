/**
 * Back-of-the-envelope capacity estimate for a chat service, as code so the
 * numbers in the README are reproducible (and pinned by a golden file).
 * Every input is an assumption, stated in the README.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

const SECONDS_PER_DAY = 86_400;

/**
 * @param {object} [input]
 * @param {number} [input.dailyActiveUsers=100e6]
 * @param {number} [input.messagesPerUserPerDay=40] messages *sent* per user
 * @param {number} [input.recipientsPerMessage=2] average members besides the sender (one-to-one = 1, groups more)
 * @param {number} [input.bytesPerMessage=300] body (~100 B) plus ids, timestamps, index overhead
 * @param {number} [input.peakFactor=3] peak traffic over the daily average
 * @param {number} [input.concurrentFraction=0.3] share of daily users connected at peak
 * @param {number} [input.connectionsPerServer=100_000] open SSE/WebSocket connections one server holds
 * @param {number} [input.heartbeatSeconds=10] heartbeat interval per connection
 * @param {number} [input.retentionDays=365]
 * @returns {object} rounded estimates
 */
export function estimate({
  dailyActiveUsers = 100e6, messagesPerUserPerDay = 40, recipientsPerMessage = 2, bytesPerMessage = 300, peakFactor = 3,
  concurrentFraction = 0.3, connectionsPerServer = 100_000, heartbeatSeconds = 10, retentionDays = 365,
} = {}) {
  const messagesPerDay = dailyActiveUsers * messagesPerUserPerDay;
  const messagesPerSecond = messagesPerDay / SECONDS_PER_DAY;
  // Fan-out on write: one inbox entry per member, sender included.
  const inboxWritesPerSecond = messagesPerSecond * (recipientsPerMessage + 1);
  const concurrentConnections = dailyActiveUsers * concurrentFraction;
  return {
    messagesPerDay,
    messagesPerSecond: Math.round(messagesPerSecond),
    peakMessagesPerSecond: Math.round(messagesPerSecond * peakFactor),
    peakInboxWritesPerSecond: Math.round(inboxWritesPerSecond * peakFactor),
    storageGBPerDay: Math.round((messagesPerDay * bytesPerMessage) / 1e9),
    storageTBRetained: Math.round((messagesPerDay * bytesPerMessage * retentionDays) / 1e12),
    concurrentConnections,
    connectionServers: Math.ceil(concurrentConnections / connectionsPerServer),
    heartbeatsPerSecond: Math.round(concurrentConnections / heartbeatSeconds),
  };
}

/** Assumptions of the scaled design (README "Going deeper", section 6). */
export const SCALE_ASSUMPTIONS = Object.freeze({
  dailyActiveUsers: 100e6,
  messagesPerUserPerDay: 40,
  peakFactor: 3,
  smallRecipients: 2, // members besides the sender in direct chats and small groups
  largeGroupShare: 0.05, // messages sent to groups above the fan-out threshold
  largeGroupMembers: 500,
  devicesPerUser: 1.3,
  onlineFraction: 0.3, // of recipient devices, connected when a message is pushed
  bytesPerMessage: 300,
  bytesPerInboxPointer: 24,
  bytesPerPush: 400, // event plus framing and TLS overhead
  replicas: 3,
  retentionDays: 365,
  concurrentFraction: 0.3,
  connectionsPerGateway: 100_000,
  gatewayHeadroom: 0.7, // run at 70% so a lost gateway (or zone) does not overload the rest
  heartbeatSeconds: 10,
  sessionMinutes: 10, // average connection lifetime on mobile (reconnect churn)
  opsPerPartitionLeader: 20_000, // appends + inbox writes per second
  tbPerNode: 4,
});

/** Smallest power of two at least n. */
const pow2 = (n) => 2 ** Math.ceil(Math.log2(Math.max(1, n)));

/**
 * Capacity of the scaled design at a multiple of the base load.
 * @param {number} [multiplier=1] 1, 10, 100 ...
 * @param {object} [overrides] any SCALE_ASSUMPTIONS field
 * @returns {object} rounded estimates
 */
export function scaleEstimate(multiplier = 1, overrides = {}) {
  const a = { ...SCALE_ASSUMPTIONS, ...overrides };
  const users = a.dailyActiveUsers * multiplier;
  const messagesPerDay = users * a.messagesPerUserPerDay;
  const avg = messagesPerDay / SECONDS_PER_DAY;
  const peak = avg * a.peakFactor;
  const small = 1 - a.largeGroupShare;
  // Fan-out on write for small conversations only (sender's own inbox included).
  const inboxWritesPeak = peak * small * (a.smallRecipients + 1);
  const recipientUsers = small * a.smallRecipients + a.largeGroupShare * a.largeGroupMembers;
  const pushesPeak = peak * recipientUsers * a.devicesPerUser * a.onlineFraction;
  const pointersPerDay = messagesPerDay * small * (a.smallRecipients + 1);
  const bytesPerDayOneCopy = messagesPerDay * a.bytesPerMessage + pointersPerDay * a.bytesPerInboxPointer;
  const tbPerYearOneCopy = (bytesPerDayOneCopy * a.retentionDays) / 1e12;
  const connections = users * a.concurrentFraction;
  const gateways = Math.ceil(connections / (a.connectionsPerGateway * a.gatewayHeadroom));
  const partitionsForOps = Math.ceil((peak + inboxWritesPeak) / a.opsPerPartitionLeader);
  const partitionsForData = Math.ceil(tbPerYearOneCopy / a.tbPerNode);
  const partitions = pow2(Math.max(partitionsForOps, partitionsForData));
  return {
    multiplier,
    dailyActiveUsers: users,
    messagesPerSecond: Math.round(avg),
    peakMessagesPerSecond: Math.round(peak),
    peakInboxWritesPerSecond: Math.round(inboxWritesPeak),
    peakDevicePushesPerSecond: Math.round(pushesPeak),
    pushEgressMBps: Math.round((pushesPeak * a.bytesPerPush) / 1e6),
    storageTBPerDay: Math.round((bytesPerDayOneCopy * a.replicas) / 1e11) / 10,
    storageTBPerYear: Math.round(tbPerYearOneCopy * a.replicas),
    concurrentConnections: connections,
    gateways,
    clientHeartbeatsPerSecond: Math.round(connections / a.heartbeatSeconds),
    presenceBatchesPerSecond: gateways,
    registryUpdatesPerSecond: Math.round(connections / (a.sessionMinutes * 60)),
    partitionsForOps,
    partitionsForData,
    partitions,
    storageNodes: partitions * a.replicas,
  };
}
