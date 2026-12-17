/**
 * Scaling, part 4: the delivery backbone. Store once, fan out, push, resume.
 *
 * Fan-out policy, decided by group size:
 *
 *   fan-out on write (members <= threshold, 100 by default)
 *     After the message is stored, a small pointer {conversationId, seq}
 *     is appended to every member's inbox (a per-user log, partitioned by
 *     user). Catching up is one query: "my inbox after position N" names
 *     exactly the conversations that changed.
 *
 *   fan-out on read (members > threshold)
 *     The message is stored once and no inbox is touched. Each member's
 *     device reads the conversation after its own cursor when it resumes.
 *     A 1,000-member group sending 10,000 messages a day would otherwise
 *     cost 10 million inbox writes a day for one group.
 *
 * Live push is the same in both modes and goes through the Router: one RPC
 * per gateway that has a recipient online. Fan-out on read removes the
 * storage write amplification, not the push to online members.
 *
 * Once a group has gone over the threshold it stays fan-out on read, even
 * if it shrinks: its messages from the fan-out-on-read period are in no
 * inbox, so a device must keep reading it by cursor.
 *
 * Resume (after every reconnect) reads, with the device's per-conversation
 * cursors: the inbox since the last resume (which small conversations
 * changed), each changed small conversation after its cursor, and every
 * large group after its cursor. The answer includes the inbox position to
 * remember for the next resume.
 * @module fanout
 *
 * @author Animesh Kumar Dubey
 */

import { ChatError } from './errors.js';

/** Groups above this many members are fanned out on read. */
export const LARGE_GROUP_THRESHOLD = 100;

/**
 * @param {number} members
 * @param {number} [threshold]
 * @returns {'write'|'read'}
 */
export function fanoutMode(members, threshold = LARGE_GROUP_THRESHOLD) {
  return members > threshold ? 'read' : 'write';
}

/** One pointer log per user: which conversation got which seq, in arrival order. */
export class UserInboxes {
  /** @type {Map<string, {conversationId: string, seq: number}[]>} */
  #logs = new Map();

  constructor() {
    this.writes = 0;
  }

  /**
   * @param {string} user
   * @param {{conversationId: string, seq: number}} pointer
   * @returns {number} the entry's inbox position (1-based)
   */
  append(user, { conversationId, seq }) {
    let log = this.#logs.get(user);
    if (!log) this.#logs.set(user, (log = []));
    log.push({ conversationId, seq });
    this.writes++;
    return log.length;
  }

  /**
   * @param {string} user
   * @param {number} after inbox position (exclusive)
   * @returns {{entries: {conversationId: string, seq: number}[], latest: number}}
   */
  since(user, after) {
    const log = this.#logs.get(user) ?? [];
    return { entries: log.slice(after), latest: log.length };
  }

  /** @param {string} user @returns {number} */
  latest(user) {
    return this.#logs.get(user)?.length ?? 0;
  }
}

/**
 * Store, fan out, push and resume, across partitions and gateways.
 */
export class DeliveryService {
  /** @type {Map<string, {members: string[], mode: 'write'|'read'}>} */
  #conversations = new Map();
  /** @type {Map<string, Set<string>>} user -> fan-out-on-read conversations */
  #largeOf = new Map();

  /**
   * @param {object} deps
   * @param {import('./partitioning.js').PartitionedMessageStore} deps.store
   * @param {UserInboxes} [deps.inboxes]
   * @param {import('./gateway.js').Router} deps.router
   * @param {number} [deps.threshold]
   */
  constructor({ store, inboxes = new UserInboxes(), router, threshold = LARGE_GROUP_THRESHOLD }) {
    this.store = store;
    this.inboxes = inboxes;
    this.router = router;
    this.threshold = threshold;
  }

  /**
   * @param {string} id
   * @param {string[]} members
   * @returns {{id: string, members: string[], mode: string}}
   */
  createConversation(id, members) {
    if (this.#conversations.has(id)) throw new ChatError(409, 'conversation exists');
    const c = { members: [...new Set(members)].sort(), mode: fanoutMode(new Set(members).size, this.threshold) };
    this.#conversations.set(id, c);
    if (c.mode === 'read') for (const m of c.members) this.#markLarge(m, id);
    return { id, ...c, members: [...c.members] };
  }

  /**
   * Adds a member; a group that grows past the threshold switches to
   * fan-out on read for good.
   * @param {string} id
   * @param {string} user
   * @returns {{id: string, members: string[], mode: string}}
   */
  addMember(id, user) {
    const c = this.#require(id);
    if (!c.members.includes(user)) c.members = [...c.members, user].sort();
    if (c.mode === 'write' && fanoutMode(c.members.length, this.threshold) === 'read') c.mode = 'read';
    if (c.mode === 'read') for (const m of c.members) this.#markLarge(m, id);
    return { id, ...c, members: [...c.members] };
  }

  #markLarge(user, id) {
    let s = this.#largeOf.get(user);
    if (!s) this.#largeOf.set(user, (s = new Set()));
    s.add(id);
  }

  #require(id) {
    const c = this.#conversations.get(id);
    if (!c) throw new ChatError(404, 'conversation not found');
    return c;
  }

  /** @param {string} id @returns {string[]} */
  members(id) {
    return [...this.#require(id).members];
  }

  /** @param {string} id @returns {'write'|'read'} */
  modeOf(id) {
    return this.#require(id).mode;
  }

  /** @param {string} user @returns {string[]} the user's fan-out-on-read conversations, sorted */
  largeGroupsOf(user) {
    return [...(this.#largeOf.get(user) ?? [])].sort();
  }

  /**
   * Sends a message: append on the partition leader (dedupe + seq), write
   * inbox pointers (fan-out on write only), then plan or perform the push.
   * @param {string} user sender
   * @param {string} device sending device (not pushed to; it has the ack)
   * @param {string} conversationId
   * @param {{body: string, clientMsgId: string}} input
   * @param {{push?: boolean}} [options] push=false returns the plan without delivering (the simulation times it)
   * @returns {{message: object, duplicate: boolean, mode: string, inboxWrites: number, plan: object|null, route: object|null}}
   */
  send(user, device, conversationId, input, { push = true } = {}) {
    const c = this.#require(conversationId);
    if (!c.members.includes(user)) throw new ChatError(404, 'conversation not found');
    const { message, duplicate } = this.store.append(conversationId, user, input);
    // A retry is answered with the stored message and is not fanned out again.
    if (duplicate) return { message, duplicate, mode: c.mode, inboxWrites: 0, plan: null, route: null };
    let inboxWrites = 0;
    if (c.mode === 'write') {
      for (const m of c.members) {
        this.inboxes.append(m, message);
        inboxWrites++;
      }
    }
    const exclude = { user, device };
    if (!push) return { message, duplicate, mode: c.mode, inboxWrites, plan: this.router.plan(c.members, { exclude }), route: null };
    const route = this.router.route(c.members, { event: 'message', id: message.id, data: message }, { exclude });
    return { message, duplicate, mode: c.mode, inboxWrites, plan: null, route };
  }

  /**
   * Everything a reconnecting device is missing, given its cursors.
   * @param {string} user
   * @param {{inboxCursor?: number, cursors?: Record<string, number>}} state what the device sends in its hello
   * @param {{limit?: number}} [options] most messages per conversation
   * @returns {{messages: object[], inboxCursor: number, reads: number, conversations: string[], hasMore: boolean}}
   */
  resume(user, { inboxCursor = 0, cursors = {} } = {}, { limit = 200 } = {}) {
    const { entries, latest } = this.inboxes.since(user, inboxCursor);
    const convs = new Set(this.largeGroupsOf(user));
    for (const e of entries) convs.add(e.conversationId);
    const messages = [];
    let hasMore = false;
    const ordered = [...convs].sort();
    for (const conv of ordered) {
      const r = this.store.read(conv, { after: cursors[conv] ?? 0, limit });
      messages.push(...r.messages);
      hasMore ||= r.hasMore;
    }
    // When a page was cut, keep the old inbox position so the next resume
    // looks at the same conversations again.
    return { messages, inboxCursor: hasMore ? inboxCursor : latest, reads: 1 + ordered.length, conversations: ordered, hasMore };
  }
}

/**
 * Daily cost of the two fan-out modes for one conversation. In both modes a
 * resume reads a conversation that changed; what differs is how the device
 * learns which ones changed:
 *
 *   write: one inbox pointer per member per message (members x messages
 *          cheap appends); a resume then reads only the conversations that
 *          changed since the last one (at most min(syncs, messages) times
 *          a day per member).
 *   read:  no inbox writes, but every resume reads the conversation by
 *          cursor whether it changed or not (members x syncs reads).
 *
 * A read query (a seek and a page) is weighted as `readWeight` pointer
 * appends. Most conversations are quiet (a direct chat with a few messages
 * a day), so reading them on every resume would be waste: fan-out on write
 * wins. Big groups are busy, and writing a pointer for every member of a
 * 1,000-member group on every message is the waste: fan-out on read wins.
 * The size threshold also bounds the work of a single send (at most 100
 * pointers).
 * @param {object} p
 * @param {number} p.members
 * @param {number} p.messagesPerDay sent in the conversation
 * @param {number} p.syncsPerMemberPerDay resumes per member (reconnects, app opens)
 * @param {number} [p.readWeight=5] cost of one resume read, in pointer appends
 * @param {number} [p.onlineFraction=0.3] members with a live connection when a message is sent
 * @param {number} [p.gateways=300] gateway nodes the online members are spread over
 * @returns {object}
 */
export function fanoutCost({ members, messagesPerDay, syncsPerMemberPerDay, readWeight = 5, onlineFraction = 0.3, gateways = 300 }) {
  const online = Math.round(members * onlineFraction);
  // Expected number of distinct gateways k random members land on.
  const touched = gateways * (1 - (1 - 1 / gateways) ** online);
  const inboxWrites = messagesPerDay * members;
  const changedReads = members * Math.min(syncsPerMemberPerDay, messagesPerDay);
  const everyReads = members * syncsPerMemberPerDay;
  const writeCost = inboxWrites + changedReads * readWeight;
  const readCost = everyReads * readWeight;
  return {
    members,
    messagesPerDay,
    mode: fanoutMode(members),
    writeMode: { inboxWrites, resumeReads: changedReads, cost: writeCost },
    readMode: { inboxWrites: 0, resumeReads: everyReads, cost: readCost },
    cheaper: readCost < writeCost ? 'read' : 'write',
    livePushesPerMessage: online,
    gatewayRpcsPerMessage: Math.round(touched),
  };
}
