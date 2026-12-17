/**
 * Wires the pieces together and, when run directly, starts the server.
 *
 *   PORT=8080 node src/index.js
 *   curl -N localhost:8080/events -H 'X-User-Id: bob'                      # terminal 1: live stream
 *   curl -s -XPOST localhost:8080/conversations -H 'X-User-Id: ana' \
 *        -H 'content-type: application/json' -d '{"type":"direct","with":"bob"}'
 *   curl -s -XPOST localhost:8080/conversations/dm:ana:bob/messages -H 'X-User-Id: ana' \
 *        -H 'content-type: application/json' -d '{"body":"hi","clientMsgId":"m1"}'
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { ChatService } from './chat.js';
import { systemClock } from './clock.js';
import { ConversationStore } from './conversations.js';
import { PresenceTracker } from './presence.js';
import { createServer } from './service.js';

export { ChatService, REPLAY_LIMIT } from './chat.js';
export { estimate as estimateCapacity } from './capacity.js';
export { ManualClock, systemClock } from './clock.js';
export { ConversationStore, directConversationId } from './conversations.js';
export { ChatError, counterIds } from './errors.js';
export { ConnectionHub } from './hub.js';
export { InboxLog } from './inbox.js';
export { PresenceTracker } from './presence.js';
export { ReceiptTracker, STATUSES } from './receipts.js';
export { createHandler, createServer, stopServer } from './service.js';
export { SseParser, formatSse } from './sse.js';

/**
 * Builds a fully wired, in-memory chat service.
 * @param {object} [options]
 * @param {{now(): number}} [options.clock]
 * @param {number} [options.presenceTimeoutMs=30000]
 * @param {() => string} [options.groupIds] id source for groups
 * @returns {ChatService}
 */
export function buildApp({ clock = systemClock, presenceTimeoutMs = 30_000, groupIds } = {}) {
  return new ChatService({
    clock,
    conversations: new ConversationStore({ clock, ...(groupIds ? { ids: groupIds } : {}) }),
    presence: new PresenceTracker({ clock, timeoutMs: presenceTimeoutMs }),
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 8080);
  const app = buildApp();
  // Expire silent devices every 10 s; contacts get "offline" events.
  setInterval(() => app.sweepPresence(), 10_000).unref();
  createServer(app).listen(port, () => console.log(`chat-app listening on :${port}`));
}
