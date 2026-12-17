/**
 * Publish-Subscribe through a broker: asynchronous, buffered fan-out between
 * services.
 *
 * Compare with the in-process observer (`behavioral/observer/event-bus.js`):
 * there, `publish` calls every subscriber synchronously, a slow subscriber
 * slows the publisher, and a subscriber that is down misses the event. Here
 * the broker sits in between:
 *
 * - each **subscription** has a pattern and **its own queue**; `publish`
 *   copies the message into every matching queue (fan-out) and returns;
 * - consumers **pull** with `poll()` and **acknowledge** with `ack()`;
 * - a polled message is invisible for `visibilityTimeoutMs`; if it is not
 *   acknowledged by then it is **delivered again** with `attempt` one higher.
 *   Delivery is at least once, so consumers must be idempotent.
 *
 * Patterns are dot-separated; `*` matches exactly one segment
 * (`orders.*` matches `orders.created`, not `orders.created.eu`).
 * Behaviour matches `fixtures/regression/pubsub.json`.
 *
 * @module microservices/pubsub/pubsub
 *
 * @author Animesh Kumar Dubey
 */

/** A topic or pattern has an empty segment, or a misplaced `*`. */
export class InvalidTopicError extends TypeError {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'InvalidTopicError';
  }
}

/** No subscription has this name. */
export class UnknownSubscriptionError extends Error {
  /** @param {string} name */
  constructor(name) {
    super(`unknown subscription "${name}"`);
    this.name = 'UnknownSubscriptionError';
  }
}

/** A subscription with this name already exists. */
export class DuplicateSubscriptionError extends Error {
  /** @param {string} name */
  constructor(name) {
    super(`subscription "${name}" already exists`);
    this.name = 'DuplicateSubscriptionError';
  }
}

/**
 * @typedef {object} Message
 * @property {string} id broker-wide id: "m1", "m2", ...
 * @property {string} topic
 * @property {string} payload
 * @property {number} attempt 1 on first delivery, 2 on the first redelivery, ...
 */

/**
 * `*` matches exactly one segment; every other segment must be equal.
 * Comparing segment counts first stops `orders.*` matching `orders.created.eu`.
 * @param {string} pattern
 * @param {string} topic
 * @returns {boolean}
 */
export function topicMatches(pattern, topic) {
  const p = pattern.split('.');
  const t = topic.split('.');
  return p.length === t.length && p.every((segment, i) => segment === '*' || segment === t[i]);
}

/**
 * @param {string} name
 * @param {boolean} allowWildcard
 */
function validate(name, allowWildcard) {
  if (typeof name !== 'string') throw new InvalidTopicError('name must be a string');
  for (const segment of name.split('.')) {
    if (segment === '') throw new InvalidTopicError(`empty segment in "${name}"`);
    // "orders.cr*" is rejected rather than read as a prefix match.
    if (segment.includes('*') && (!allowWildcard || segment !== '*')) {
      throw new InvalidTopicError(`invalid wildcard in "${name}"`);
    }
  }
}

/** The broker: topics, subscriptions, pull, ack and redelivery. */
export class PubSubBroker {
  /** @type {Map<string, {pattern: string, queue: Array<{id: string, topic: string, payload: string, attempts: number, visibleAt: number}>}>} */
  #subscriptions = new Map();
  #nextId = 0;
  #timeoutMs;
  #now;

  /**
   * @param {object} options
   * @param {number} options.visibilityTimeoutMs how long a polled message stays invisible (>= 1)
   * @param {() => number} [options.now] clock in milliseconds; defaults to Date.now
   */
  constructor({ visibilityTimeoutMs, now = Date.now }) {
    if (!Number.isInteger(visibilityTimeoutMs) || visibilityTimeoutMs < 1) {
      throw new RangeError('visibilityTimeoutMs must be a positive integer');
    }
    this.#timeoutMs = visibilityTimeoutMs;
    this.#now = now;
  }

  /**
   * @param {string} name
   * @returns {{pattern: string, queue: any[]}}
   */
  #get(name) {
    const sub = this.#subscriptions.get(name);
    if (!sub) throw new UnknownSubscriptionError(name);
    return sub;
  }

  /**
   * Creates a subscription; only messages published from now on reach it.
   * @param {string} subscription unique name
   * @param {string} pattern may use `*` segments
   * @throws {InvalidTopicError | DuplicateSubscriptionError}
   */
  subscribe(subscription, pattern) {
    if (typeof subscription !== 'string' || subscription.trim() === '') {
      throw new TypeError('subscription name must not be blank');
    }
    validate(pattern, true);
    if (this.#subscriptions.has(subscription)) throw new DuplicateSubscriptionError(subscription);
    this.#subscriptions.set(subscription, { pattern, queue: [] });
  }

  /**
   * Deletes a subscription and its queue.
   * @param {string} subscription
   * @returns {boolean} false if it did not exist
   */
  unsubscribe(subscription) {
    return this.#subscriptions.delete(subscription);
  }

  /**
   * Copies the message into every matching queue. With no match it is
   * dropped: this broker keeps no history for late subscribers.
   * @param {string} topic concrete topic (no `*`)
   * @param {string} payload
   * @returns {string} the message id
   * @throws {InvalidTopicError}
   */
  publish(topic, payload) {
    validate(topic, false);
    const id = `m${++this.#nextId}`;
    for (const sub of this.#subscriptions.values()) {
      if (topicMatches(sub.pattern, topic)) {
        // A separate entry per queue: an ack in one subscription must not touch another's copy.
        sub.queue.push({ id, topic, payload, attempts: 0, visibleAt: -Infinity });
      }
    }
    return id;
  }

  /**
   * Receives up to `maxMessages` visible messages, oldest first. Each one
   * becomes invisible for the visibility timeout; a message whose timeout has
   * passed (at exactly the timeout, too) is visible again and, being older,
   * comes before newer ones.
   * @param {string} subscription
   * @param {number} maxMessages >= 1
   * @returns {Message[]}
   * @throws {RangeError | UnknownSubscriptionError}
   */
  poll(subscription, maxMessages) {
    if (!Number.isInteger(maxMessages) || maxMessages < 1) {
      throw new RangeError('maxMessages must be a positive integer');
    }
    const sub = this.#get(subscription);
    const now = this.#now();
    const out = [];
    for (const entry of sub.queue) {
      if (out.length === maxMessages) break;
      if (entry.visibleAt <= now) {
        entry.attempts += 1;
        entry.visibleAt = now + this.#timeoutMs;
        out.push({ id: entry.id, topic: entry.topic, payload: entry.payload, attempt: entry.attempts });
      }
    }
    return out;
  }

  /**
   * Confirms processing; the message leaves the queue for good.
   * @param {string} subscription
   * @param {string} messageId
   * @returns {boolean} false for an unknown, already acknowledged or never delivered message
   * @throws {UnknownSubscriptionError}
   */
  ack(subscription, messageId) {
    const { queue } = this.#get(subscription);
    const i = queue.findIndex((e) => e.id === messageId && e.attempts >= 1);
    if (i === -1) return false;
    queue.splice(i, 1);
    return true;
  }

  /**
   * @param {string} subscription
   * @returns {number} messages still queued, waiting or in flight
   * @throws {UnknownSubscriptionError}
   */
  pendingCount(subscription) {
    return this.#get(subscription).queue.length;
  }
}
