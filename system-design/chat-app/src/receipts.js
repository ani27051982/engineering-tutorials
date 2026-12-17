/**
 * Example 2: delivery receipts (sent, delivered, read).
 *
 * Storing a status per (message, recipient) costs one row per recipient for
 * every message, and in a 200-person group that is 200 writes per message.
 * Because messages in a conversation are totally ordered by `seq`, a
 * receipt can be a *watermark* instead: "Ana has received everything up to
 * seq 41 and read everything up to seq 37". Two numbers per member per
 * conversation, however long the history, and one "read" receipt covers
 * every earlier message at once (which is also how the user experiences it:
 * opening a chat reads all of it).
 *
 * Watermarks only move forward. Receipts arrive over unreliable networks,
 * out of order and duplicated, so a late "read up to 3" after "read up to
 * 7" must be ignored, not applied.
 *
 * For a message, a recipient's status is:
 *   read       if read watermark >= seq
 *   delivered  if delivered watermark >= seq
 *   sent       otherwise (stored on the server, not yet on any device)
 * and the message's overall status is the *weakest* recipient's (the
 * double tick turns blue only when everyone has read it).
 * @module receipts
 *
 * @author Animesh Kumar Dubey
 */

/** Receipt states, weakest first. */
export const STATUSES = Object.freeze(['sent', 'delivered', 'read']);

/** Per-(conversation, user) watermarks. */
export class ReceiptTracker {
  /** @type {Map<string, Map<string, {delivered: number, read: number}>>} */
  #marks = new Map();

  #entry(conversationId, user) {
    let conv = this.#marks.get(conversationId);
    if (!conv) this.#marks.set(conversationId, (conv = new Map()));
    let e = conv.get(user);
    if (!e) conv.set(user, (e = { delivered: 0, read: 0 }));
    return e;
  }

  /**
   * Records that `user` has received every message up to `seq`.
   * @param {string} conversationId
   * @param {string} user
   * @param {number} seq
   * @returns {boolean} true if the watermark moved
   */
  markDelivered(conversationId, user, seq) {
    const e = this.#entry(conversationId, user);
    if (seq <= e.delivered) return false;
    e.delivered = seq;
    return true;
  }

  /**
   * Records that `user` has read every message up to `seq`. Reading
   * implies receiving, so the delivered watermark moves too.
   * @param {string} conversationId
   * @param {string} user
   * @param {number} seq
   * @returns {boolean} true if either watermark moved
   */
  markRead(conversationId, user, seq) {
    const e = this.#entry(conversationId, user);
    const moved = seq > e.read || seq > e.delivered;
    e.read = Math.max(e.read, seq);
    e.delivered = Math.max(e.delivered, seq);
    return moved;
  }

  /**
   * @param {string} conversationId
   * @param {string} user
   * @returns {{delivered: number, read: number}} a copy of the watermarks (0 = nothing yet)
   */
  watermarks(conversationId, user) {
    const e = this.#marks.get(conversationId)?.get(user);
    return e ? { ...e } : { delivered: 0, read: 0 };
  }

  /**
   * The status of one message as its sender sees it.
   * @param {{conversationId: string, seq: number, sender: string}} message
   * @param {string[]} members current members of the conversation
   * @returns {{seq: number, status: string, recipients: {user: string, status: string}[]}}
   */
  status(message, members) {
    const recipients = members
      .filter((m) => m !== message.sender)
      .sort()
      .map((user) => {
        const w = this.watermarks(message.conversationId, user);
        const status = w.read >= message.seq ? 'read' : w.delivered >= message.seq ? 'delivered' : 'sent';
        return { user, status };
      });
    // The weakest recipient decides; a conversation with no other member
    // (everyone left the group) stays at "sent".
    const rank = recipients.length === 0 ? 0 : Math.min(...recipients.map((r) => STATUSES.indexOf(r.status)));
    return { seq: message.seq, status: STATUSES[rank], recipients };
  }
}
