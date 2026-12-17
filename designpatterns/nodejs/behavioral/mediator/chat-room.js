/**
 * Mediator pattern: users talk to a chat room, never to each other.
 *
 * - `ChatMediator` (typedef) is what a user may ask of its room.
 * - `ChatRoom` is the concrete mediator: it owns membership and delivery.
 * - `User` is a colleague: it knows its name, its room and its own inbox,
 *   and has no reference to any other user.
 *
 * Behaviour matches `fixtures/regression/mediator.json`.
 *
 * @module behavioral/mediator/chat-room
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown when a user is (or is not) in the room against the rules. */
export class MembershipError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'MembershipError';
  }
}

/**
 * The mediator interface the users depend on.
 * @typedef {object} ChatMediator
 * @property {(sender: User, text: string) => number} broadcast deliver to every other member; returns the count
 * @property {(sender: User, recipientName: string, text: string) => void} direct deliver to one member
 */

/** A chat participant. It only talks to its mediator. */
export class User {
  #room;
  /** @type {string[]} */
  #inbox = [];

  /**
   * @param {string} name
   * @param {ChatMediator} room the mediator (joining is a separate step)
   */
  constructor(name, room) {
    this.name = name;
    this.#room = room;
  }

  /**
   * Broadcasts through the room.
   * @param {string} text
   * @returns {number} how many members received it
   */
  send(text) {
    return this.#room.broadcast(this, text);
  }

  /**
   * Sends to one member, named rather than referenced.
   * @param {string} recipientName
   * @param {string} text
   * @returns {void}
   */
  sendTo(recipientName, text) {
    this.#room.direct(this, recipientName, text);
  }

  /**
   * Called by the room to deliver a message. Not for other users.
   * @param {string} message
   */
  receive(message) {
    this.#inbox.push(message);
  }

  /** @returns {string[]} a copy of every message delivered so far, oldest first */
  received() {
    return [...this.#inbox];
  }
}

/**
 * The concrete mediator. Members are kept in join order (a `Map` keeps
 * insertion order), which is also delivery order; lookup is by name.
 * @implements {ChatMediator}
 */
export class ChatRoom {
  /** @type {Map<string, User>} */
  #members = new Map();

  /**
   * @param {User} user
   * @throws {MembershipError} if a member with that name is already here
   */
  join(user) {
    if (this.#members.has(user.name)) throw new MembershipError(`${user.name} is already in the room`);
    this.#members.set(user.name, user);
  }

  /**
   * Removes a member; it keeps the messages it already received.
   * @param {User} user
   * @throws {MembershipError} if the user is not a member
   */
  leave(user) {
    this.#requireMember(user);
    this.#members.delete(user.name);
  }

  /** @returns {string[]} member names in join order */
  members() {
    return [...this.#members.keys()];
  }

  /**
   * Delivers `"<sender>: <text>"` to everyone except the sender.
   * @param {User} sender
   * @param {string} text
   * @returns {number} recipients count
   * @throws {MembershipError} if the sender is not a member
   */
  broadcast(sender, text) {
    this.#requireMember(sender);
    // Copy first: a receive() that makes someone leave must not change the
    // collection we are walking.
    const recipients = [...this.#members.values()].filter((u) => u !== sender);
    for (const user of recipients) user.receive(`${sender.name}: ${text}`);
    return recipients.length;
  }

  /**
   * Delivers `"<sender> (direct): <text>"` to one member.
   * @param {User} sender
   * @param {string} recipientName
   * @param {string} text
   * @returns {void}
   * @throws {MembershipError} if sender or recipient is not a member
   * @throws {RangeError} if the recipient is the sender
   */
  direct(sender, recipientName, text) {
    this.#requireMember(sender);
    const recipient = this.#members.get(recipientName);
    if (!recipient) throw new MembershipError(`${recipientName} is not in the room`);
    if (recipient === sender) throw new RangeError('cannot send a direct message to yourself');
    recipient.receive(`${sender.name} (direct): ${text}`);
  }

  /**
   * Identity, not just the name: an outsider sharing a member's name must
   * not be able to speak for that member.
   * @param {User} user
   */
  #requireMember(user) {
    if (this.#members.get(user.name) !== user) throw new MembershipError(`${user.name} is not in the room`);
  }
}
