/**
 * The chat service: the five examples working together, with no HTTP.
 *
 *   send   -> ConversationStore.append   (assigns seq, dedupes retries)
 *          -> InboxLog.append per member (fan-out on write)
 *          -> ConnectionHub.send         (real-time push to online devices)
 *          -> ReceiptTracker             (written to the stream = delivered)
 *   sync   -> InboxLog.sync / ack        (offline devices catch up)
 *   connect-> replay after Last-Event-ID, then live events, presence online
 *
 * Event types pushed to devices:
 *   message   id = inboxSeq, data = the inbox entry
 *   receipt   data = {conversationId, user, delivered, read} watermarks
 *   presence  data = {user, online, devices, lastSeen}
 *   resync    data = {latest}: the replay was capped, page through GET /sync;
 *             until the device has acked `latest`, live messages carry no id
 * @module chat
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { ConversationStore } from './conversations.js';
import { ChatError } from './errors.js';
import { ConnectionHub } from './hub.js';
import { InboxLog } from './inbox.js';
import { PresenceTracker } from './presence.js';
import { ReceiptTracker } from './receipts.js';

/** Most entries replayed when a device connects; beyond that it must sync. */
export const REPLAY_LIMIT = 500;

/** Orchestrates conversations, inboxes, receipts, presence and push. */
export class ChatService {
  /** @type {WeakMap<object, object>} sink -> the wrapper registered in the hub, for streams with a gap */
  #gapSinks = new WeakMap();

  /**
   * @param {object} [deps] every part is injectable; defaults are in-memory
   * @param {{now(): number}} [deps.clock]
   * @param {ConversationStore} [deps.conversations]
   * @param {ReceiptTracker} [deps.receipts]
   * @param {PresenceTracker} [deps.presence]
   * @param {InboxLog} [deps.inbox]
   * @param {ConnectionHub} [deps.hub]
   */
  constructor({ clock = systemClock, conversations, receipts, presence, inbox, hub } = {}) {
    this.clock = clock;
    this.conversations = conversations ?? new ConversationStore({ clock });
    this.receipts = receipts ?? new ReceiptTracker();
    this.presence = presence ?? new PresenceTracker({ clock });
    this.inbox = inbox ?? new InboxLog();
    this.hub = hub ?? new ConnectionHub();
  }

  // -- conversations ---------------------------------------------------------

  /**
   * @param {string} user
   * @param {string} other
   * @returns {object} the direct conversation
   */
  openDirect(user, other) {
    return this.conversations.openDirect(user, other);
  }

  /**
   * @param {string} user the creator
   * @param {{name?: unknown, members?: unknown}} input
   * @returns {object} the new group
   */
  createGroup(user, input) {
    return this.conversations.createGroup(user, input);
  }

  /**
   * @param {string} user who adds
   * @param {string} conversationId
   * @param {string} member who is added
   * @returns {object} the group
   */
  addMember(user, conversationId, member) {
    return this.conversations.addMember(conversationId, user, member);
  }

  /**
   * @param {string} user who removes (or leaves)
   * @param {string} conversationId
   * @param {string} member who is removed
   * @returns {object} the group
   */
  removeMember(user, conversationId, member) {
    return this.conversations.removeMember(conversationId, user, member);
  }

  /**
   * @param {string} user
   * @returns {object[]} the user's conversations
   */
  conversationsOf(user) {
    return this.conversations.conversationsOf(user);
  }

  /**
   * @param {string} user must be a member
   * @param {string} conversationId
   * @param {{after?: number, limit?: number}} [page]
   * @returns {{messages: object[], hasMore: boolean}}
   */
  history(user, conversationId, page) {
    return this.conversations.messages(conversationId, user, page);
  }

  // -- messages ----------------------------------------------------------------

  /**
   * Sends a message: store, fan out to every member's inbox, push to
   * connected devices, record deliveries.
   * @param {string} user sender
   * @param {string} conversationId
   * @param {{body?: unknown, clientMsgId?: unknown}} input
   * @returns {{message: object, duplicate: boolean}}
   */
  send(user, conversationId, input) {
    const { message, duplicate } = this.conversations.append(conversationId, user, input);
    // A retry must not be fanned out again: every member already has it.
    if (duplicate) return { message, duplicate };
    for (const member of this.conversations.members(conversationId)) {
      // The sender's inbox gets it too, so their *other* devices see what
      // they sent from this one.
      const entry = this.inbox.append(member, message);
      const reached = this.hub.send(member, { id: entry.inboxSeq, event: 'message', data: entry });
      if (member !== user && reached > 0) this.#delivered(member, conversationId, message.seq);
    }
    return { message, duplicate };
  }

  /**
   * Marks everything up to `seq` as read by `user`.
   * @param {string} user
   * @param {string} conversationId
   * @param {unknown} seq
   * @returns {{delivered: number, read: number}} the user's watermarks
   * @throws {ChatError} 400 for a seq that does not exist yet
   */
  markRead(user, conversationId, seq) {
    this.conversations.requireMember(conversationId, user);
    const last = this.conversations.get(conversationId).lastSeq;
    if (!Number.isInteger(seq) || seq < 1 || seq > last) throw new ChatError(400, `"seq" must be 1-${last}`);
    if (this.receipts.markRead(conversationId, user, seq)) this.#announceReceipt(conversationId, user);
    return this.receipts.watermarks(conversationId, user);
  }

  /**
   * The receipt status of one message.
   * @param {string} user must be a member
   * @param {string} conversationId
   * @param {number} seq
   * @returns {{seq: number, status: string, recipients: object[]}}
   * @throws {ChatError} 404 if there is no such message
   */
  receiptStatus(user, conversationId, seq) {
    this.conversations.requireMember(conversationId, user);
    const message = Number.isInteger(seq) ? this.conversations.message(conversationId, seq) : null;
    if (!message) throw new ChatError(404, 'message not found');
    return this.receipts.status(message, this.conversations.membersAt(conversationId, seq));
  }

  #delivered(user, conversationId, seq) {
    if (this.receipts.markDelivered(conversationId, user, seq)) this.#announceReceipt(conversationId, user);
  }

  /** Tells the other members that `user`'s watermarks moved (the ticks change). */
  #announceReceipt(conversationId, user) {
    const data = { conversationId, user, ...this.receipts.watermarks(conversationId, user) };
    for (const member of this.conversations.members(conversationId)) {
      if (member !== user) this.hub.send(member, { event: 'receipt', data });
    }
  }

  /** Records deliveries for a batch of inbox entries the user now has. */
  #deliveredBatch(user, entries) {
    const highest = new Map();
    for (const e of entries) {
      if (e.sender !== user) highest.set(e.conversationId, Math.max(highest.get(e.conversationId) ?? 0, e.seq));
    }
    for (const [conversationId, seq] of highest) {
      // The user may have left the group since; then nobody cares.
      if (this.conversations.isMember(conversationId, user)) this.#delivered(user, conversationId, seq);
    }
  }

  // -- offline sync ------------------------------------------------------------

  /**
   * Entries the device has not acknowledged. Returning them counts as
   * delivery: they are now on the device.
   * @param {string} user
   * @param {string} device
   * @param {number} [limit]
   * @returns {{entries: object[], nextCursor: number, hasMore: boolean, cursor: number}}
   */
  sync(user, device, limit) {
    const result = this.inbox.sync(user, device, limit);
    this.#deliveredBatch(user, result.entries);
    return { ...result, cursor: this.inbox.cursor(user, device) };
  }

  /**
   * @param {string} user
   * @param {string} device
   * @param {unknown} position
   * @returns {{cursor: number}}
   */
  ack(user, device, position) {
    return { cursor: this.inbox.ack(user, device, position) };
  }

  // -- real-time connections and presence --------------------------------------

  /**
   * Opens a device's live stream: replays what it missed, registers it for
   * live events and marks the user online.
   *
   * Replay and registration run in one synchronous step, so no message can
   * be appended in between (Node runs one callback at a time). A
   * multi-threaded or multi-server version must register first and replay
   * second, and let the client drop duplicates by event id.
   * @param {string} user
   * @param {string} device
   * @param {import('./hub.js').Sink} sink
   * @param {{lastEventId?: number|null}} [options] resume point; the device's cursor when absent
   * @returns {{replayed: number, resync: boolean}}
   */
  connect(user, device, sink, { lastEventId = null } = {}) {
    const latest = this.inbox.latest(user);
    // An id from the future (another server's numbering, a forged header)
    // would skip messages, so it is ignored in favour of the cursor.
    const from = Number.isInteger(lastEventId) && lastEventId >= 0 && lastEventId <= latest ? lastEventId : this.inbox.cursor(user, device);
    const { entries, hasMore } = this.inbox.read(user, from, REPLAY_LIMIT);
    for (const entry of entries) sink.send({ id: entry.inboxSeq, event: 'message', data: entry });
    if (hasMore) sink.send({ event: 'resync', data: { latest } });
    this.#deliveredBatch(user, entries);
    this.hub.connect(user, device, hasMore ? this.#gapSink(user, device, sink, latest) : sink);
    this.heartbeat(user, device);
    return { replayed: entries.length, resync: hasMore };
  }

  /**
   * After a capped replay the device misses the entries up to `latest` until
   * it has synced them. Live messages go out without an id meanwhile, so its
   * Last-Event-ID stays in front of the gap and a dropped connection resumes
   * there. They do not count as delivered either: a delivered watermark says
   * "everything up to here", and the gap is not on the device yet.
   */
  #gapSink(user, device, sink, latest) {
    const wrapper = {
      send: (event) => {
        if (event.id === undefined || this.inbox.cursor(user, device) >= latest) return sink.send(event);
        sink.send({ event: event.event, data: event.data });
        return false;
      },
      close: () => sink.close(),
    };
    this.#gapSinks.set(sink, wrapper);
    return wrapper;
  }

  /**
   * A device's stream closed.
   * @param {string} user
   * @param {string} device
   * @param {import('./hub.js').Sink} sink
   * @returns {void}
   */
  disconnect(user, device, sink) {
    // Only the registered connection may take the device offline; a stale
    // connection closing late must not (see ConnectionHub.disconnect).
    if (this.hub.disconnect(user, device, this.#gapSinks.get(sink) ?? sink) && this.presence.disconnect(user, device)) this.#announcePresence(user);
  }

  /**
   * @param {string} user
   * @param {string} device
   * @returns {object} the user's presence status
   */
  heartbeat(user, device) {
    if (this.presence.heartbeat(user, device)) this.#announcePresence(user);
    return this.presence.status(user);
  }

  /**
   * @param {string} user
   * @returns {object} presence status
   */
  presenceOf(user) {
    return this.presence.status(user);
  }

  /**
   * Presence as another user may see it: only of people they share a
   * conversation with. Anyone else gets 404, so a stranger cannot watch when
   * somebody is online (or find out who exists).
   * @param {string} viewer
   * @param {string} user
   * @returns {object} presence status
   * @throws {ChatError} 404 if the two share no conversation
   */
  presenceSeenBy(viewer, user) {
    if (viewer !== user && !this.contacts(viewer).includes(user)) throw new ChatError(404, 'user not found');
    return this.presenceOf(user);
  }

  /**
   * Expires silent devices and tells contacts who went offline. Call it on
   * a timer (index.js) or by hand in tests.
   * @returns {string[]} users that went offline
   */
  sweepPresence() {
    const gone = this.presence.sweep();
    for (const user of gone) this.#announcePresence(user);
    return gone;
  }

  /**
   * @param {string} user
   * @returns {string[]} everyone who shares a conversation with the user
   */
  contacts(user) {
    const out = new Set();
    for (const c of this.conversations.conversationsOf(user)) for (const m of c.members) if (m !== user) out.add(m);
    return [...out].sort();
  }

  #announcePresence(user) {
    const data = this.presence.status(user);
    for (const contact of this.contacts(user)) this.hub.send(contact, { event: 'presence', data });
  }
}
