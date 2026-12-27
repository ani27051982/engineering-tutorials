/**
 * Example 1: conversations and per-conversation ordering.
 *
 * Every conversation (one-to-one or group) owns a counter. Appending a
 * message takes the next value, `seq`, and that number *is* the order:
 * every member, on every device, sorts by `seq` and so sees the same
 * history, whatever order the packets happened to arrive in. Client clocks
 * are never used for ordering because phones disagree about the time.
 *
 * Why per conversation and not one global counter? A global sequence would
 * make every message in the system contend on one number. Conversations
 * are independent, so each one can live on a different shard (shard by
 * conversation id) and still have a total order inside it, which is all a
 * reader can observe.
 *
 * Retries are idempotent: the client sends a `clientMsgId` with each
 * message, and a retry with the same id returns the message that was
 * already stored instead of appending a duplicate. Mobile networks drop
 * acknowledgements all the time, so without this the same text would
 * appear twice.
 * @module conversations
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { ChatError, counterIds } from './errors.js';

/** Longest accepted message body, in characters. */
export const MAX_BODY_CHARS = 4000;
/** Largest group, creator included. Fan-out cost grows with group size. */
export const MAX_GROUP_MEMBERS = 256;
/** User ids: letters, digits, '_' and '-', 1 to 32 characters. */
export const USER_ID_PATTERN = /^[A-Za-z0-9_-]{1,32}$/;
/** Client message ids: 1 to 64 printable ASCII characters. */
export const CLIENT_MSG_ID_PATTERN = /^[\x21-\x7e]{1,64}$/;
/** Largest page of history returned at once. */
export const MAX_PAGE = 200;

/**
 * The id of the one-to-one conversation between two users. Sorting the two
 * ids makes it the same whoever opens it first, so "open chat with Bob"
 * from either side lands in one conversation instead of two.
 * @param {string} a
 * @param {string} b
 * @returns {string}
 */
export function directConversationId(a, b) {
  const [x, y] = [a, b].sort();
  return `dm:${x}:${y}`;
}

/**
 * Throws a 400 unless `user` is a well-formed user id.
 * @param {unknown} user
 * @param {string} [what='user id']
 * @returns {string}
 */
export function checkUserId(user, what = 'user id') {
  if (typeof user !== 'string' || !USER_ID_PATTERN.test(user)) throw new ChatError(400, `invalid ${what}`);
  return user;
}

/**
 * In-memory conversation store. In production this is a table keyed by
 * (conversation id, seq), sharded by conversation id (Cassandra, HBase,
 * DynamoDB...), and the counter is a conditional update on the
 * conversation row.
 */
export class ConversationStore {
  /** @type {Map<string, {id: string, type: 'direct'|'group', name: string|null, creator: string|null, members: Set<string>, stays: Map<string, number[][]>, createdAt: number, messages: object[], byClientId: Map<string, number>}>} */
  // stays: user -> [lastSeq when they joined, lastSeq when they left]; the messages in between were sent to them.
  #conversations = new Map();

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock] timestamps for messages
   * @param {() => string} [options.ids] id source for group conversations
   */
  constructor({ clock = systemClock, ids = counterIds('g') } = {}) {
    this.clock = clock;
    this.ids = ids;
  }

  /**
   * Opens (or returns the existing) one-to-one conversation.
   * @param {string} a one participant
   * @param {string} b the other participant
   * @returns {object} the conversation summary
   * @throws {ChatError} 400 for bad ids or a chat with yourself
   */
  openDirect(a, b) {
    checkUserId(a);
    checkUserId(b);
    if (a === b) throw new ChatError(400, 'a direct conversation needs two different users');
    const id = directConversationId(a, b);
    if (!this.#conversations.has(id)) this.#create(id, 'direct', null, null, [a, b]);
    return this.get(id);
  }

  /**
   * Creates a group conversation; the creator is always a member.
   * @param {string} creator
   * @param {{name?: unknown, members?: unknown}} input
   * @returns {object} the conversation summary
   * @throws {ChatError} 400 on bad input or too many members
   */
  createGroup(creator, { name, members = [] } = {}) {
    checkUserId(creator);
    if (typeof name !== 'string' || name.trim() === '' || name.length > 100) throw new ChatError(400, 'group name must be 1-100 characters');
    if (!Array.isArray(members)) throw new ChatError(400, '"members" must be an array of user ids');
    const all = new Set([creator, ...members.map((m) => checkUserId(m, 'member id'))]);
    if (all.size > MAX_GROUP_MEMBERS) throw new ChatError(400, `a group has at most ${MAX_GROUP_MEMBERS} members`);
    return this.get(this.#create(this.ids(), 'group', name.trim(), creator, [...all]));
  }

  #create(id, type, name, creator, members) {
    this.#conversations.set(id, {
      id, type, name, creator, members: new Set(members), stays: new Map(members.map((m) => [m, [[0, Infinity]]])), createdAt: this.clock.now(), messages: [], byClientId: new Map(),
    });
    return id;
  }

  #require(id) {
    const conv = this.#conversations.get(id);
    if (!conv) throw new ChatError(404, 'conversation not found');
    return conv;
  }

  /**
   * Fails unless `user` is a member. Non-members get 404, not 403, so the
   * API does not reveal which conversation ids exist.
   * @param {string} id
   * @param {string} user
   * @returns {void}
   * @throws {ChatError} 404
   */
  requireMember(id, user) {
    const conv = this.#conversations.get(id);
    if (!conv || !conv.members.has(user)) throw new ChatError(404, 'conversation not found');
  }

  /**
   * @param {string} id
   * @returns {{id: string, type: string, name: string|null, creator: string|null, members: string[], lastSeq: number, createdAt: string}}
   * @throws {ChatError} 404
   */
  get(id) {
    const c = this.#require(id);
    return {
      id: c.id, type: c.type, name: c.name, creator: c.creator, members: [...c.members].sort(),
      lastSeq: c.messages.length, createdAt: new Date(c.createdAt).toISOString(),
    };
  }

  /**
   * @param {string} id
   * @returns {string[]} member ids, sorted
   */
  members(id) {
    return [...this.#require(id).members].sort();
  }

  /**
   * The current members a message was sent to. Someone added after it was
   * sent is left out: it is not in their inbox, so waiting for them to read
   * it would turn a "read" message back to "sent".
   * @param {string} id
   * @param {number} seq
   * @returns {string[]} user ids, sorted
   */
  membersAt(id, seq) {
    const c = this.#require(id);
    return [...c.members].filter((user) => c.stays.get(user).some(([from, to]) => from < seq && seq <= to)).sort();
  }

  /**
   * @param {string} id
   * @param {string} user
   * @returns {boolean}
   */
  isMember(id, user) {
    return this.#conversations.get(id)?.members.has(user) ?? false;
  }

  /**
   * Adds a member to a group. Any member may invite.
   * @param {string} id
   * @param {string} actor who is adding
   * @param {string} user who is added
   * @returns {object} the conversation summary
   * @throws {ChatError} 400 for direct chats or a full group, 404 if actor is not a member
   */
  addMember(id, actor, user) {
    this.requireMember(id, actor);
    checkUserId(user, 'member id');
    const c = this.#require(id);
    if (c.type !== 'group') throw new ChatError(400, 'members can only be added to group conversations');
    if (!c.members.has(user) && c.members.size >= MAX_GROUP_MEMBERS) throw new ChatError(400, `a group has at most ${MAX_GROUP_MEMBERS} members`);
    if (!c.members.has(user)) {
      c.members.add(user);
      c.stays.set(user, [...(c.stays.get(user) ?? []), [c.messages.length, Infinity]]);
    }
    return this.get(id);
  }

  /**
   * Removes a member from a group. Anyone may leave; only the creator may
   * remove someone else.
   * @param {string} id
   * @param {string} actor
   * @param {string} user
   * @returns {object} the conversation summary
   * @throws {ChatError} 400 for direct chats, 403 if not allowed, 404 if not a member
   */
  removeMember(id, actor, user) {
    this.requireMember(id, actor);
    const c = this.#require(id);
    if (c.type !== 'group') throw new ChatError(400, 'nobody can leave a direct conversation');
    if (actor !== user && actor !== c.creator) throw new ChatError(403, 'only the creator can remove other members');
    if (!c.members.has(user)) throw new ChatError(404, 'not a member');
    c.members.delete(user);
    const stays = c.stays.get(user);
    const last = stays.at(-1);
    last[1] = c.messages.length;
    // Nothing was sent meanwhile: forget it, so joining and leaving in a loop does not pile up.
    if (last[0] === last[1]) stays.pop();
    if (stays.length === 0) c.stays.delete(user);
    return this.get(id);
  }

  /**
   * Appends a message and assigns its sequence number.
   * @param {string} id conversation id
   * @param {string} sender must be a member
   * @param {{body?: unknown, clientMsgId?: unknown}} input
   * @returns {{message: {conversationId: string, seq: number, sender: string, body: string, clientMsgId: string, sentAt: string}, duplicate: boolean}}
   * @throws {ChatError} 400 on bad input, 404 if not a member
   */
  append(id, sender, { body, clientMsgId } = {}) {
    this.requireMember(id, sender);
    if (typeof body !== 'string' || body.length === 0) throw new ChatError(400, '"body" must be a non-empty string');
    if (body.length > MAX_BODY_CHARS) throw new ChatError(400, `"body" is longer than ${MAX_BODY_CHARS} characters`);
    if (typeof clientMsgId !== 'string' || !CLIENT_MSG_ID_PATTERN.test(clientMsgId)) {
      throw new ChatError(400, '"clientMsgId" must be 1-64 printable ASCII characters');
    }
    const c = this.#require(id);
    // The idempotency key includes the sender: two users may well pick the
    // same client id, and that must not merge their messages.
    const key = `${sender}\u0000${clientMsgId}`;
    const existing = c.byClientId.get(key);
    if (existing !== undefined) return { message: { ...c.messages[existing - 1] }, duplicate: true };
    const message = {
      conversationId: id, seq: c.messages.length + 1, sender, body, clientMsgId, sentAt: new Date(this.clock.now()).toISOString(),
    };
    c.messages.push(message);
    c.byClientId.set(key, message.seq);
    return { message: { ...message }, duplicate: false };
  }

  /**
   * One page of history after a sequence number. Messages are stored at
   * index seq - 1, so a page is a slice, not a scan.
   * @param {string} id
   * @param {string} user must be a member
   * @param {{after?: number, limit?: number}} [page]
   * @returns {{messages: object[], hasMore: boolean}}
   * @throws {ChatError} 400 on a bad page, 404 if not a member
   */
  messages(id, user, { after = 0, limit = 50 } = {}) {
    this.requireMember(id, user);
    if (!Number.isInteger(after) || after < 0) throw new ChatError(400, '"after" must be a non-negative integer');
    if (!Number.isInteger(limit) || limit < 1 || limit > MAX_PAGE) throw new ChatError(400, `"limit" must be 1-${MAX_PAGE}`);
    const all = this.#require(id).messages;
    const page = all.slice(after, after + limit).map((m) => ({ ...m }));
    return { messages: page, hasMore: after + limit < all.length };
  }

  /**
   * @param {string} id
   * @param {number} seq
   * @returns {object|null} the message with that seq
   */
  message(id, seq) {
    const m = this.#require(id).messages[seq - 1];
    return m ? { ...m } : null;
  }

  /**
   * @param {string} user
   * @returns {object[]} summaries of the user's conversations, by id
   */
  conversationsOf(user) {
    return [...this.#conversations.values()].filter((c) => c.members.has(user)).map((c) => this.get(c.id)).sort((a, b) => a.id.localeCompare(b.id));
  }
}
