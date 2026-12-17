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
