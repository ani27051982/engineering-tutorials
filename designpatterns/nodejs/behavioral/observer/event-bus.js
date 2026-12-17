/**
 * Observer pattern: an in-process publish/subscribe event bus.
 *
 * Publishers and subscribers only know the bus and a topic name, never each
 * other. Rules (matching `fixtures/regression/observer.json`):
 *
 * - delivery follows subscription order;
 * - subscribing the same subscriber to the same topic twice is ignored;
 * - unsubscribing someone who is not subscribed is a no-op;
 * - topics are isolated; publishing to a topic with no subscribers is fine.
 *
 * Node's built-in `EventEmitter` is the everyday tool for this, but it
 * happily registers the same listener twice. Writing the bus by hand shows
 * the pattern and lets us choose the semantics.
 *
 * @module behavioral/observer/event-bus
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The observer interface.
 * @typedef {object} Subscriber
 * @property {string} name used in logs and errors
 * @property {(topic: string, message: unknown) => void} update called once per published message
 */

/** Synchronous, in-memory event bus. */
export class EventBus {
  /** @type {Map<string, Subscriber[]>} topic -> subscribers in subscription order */
  #topics = new Map();

  /**
   * Adds a subscriber to a topic.
   * @param {Subscriber} subscriber
   * @param {string} topic
   * @returns {boolean} false if it was already subscribed (duplicate ignored)
   */
  subscribe(subscriber, topic) {
    if (!subscriber || typeof subscriber.update !== 'function') {
      throw new TypeError('subscriber must have an update(topic, message) method');
    }
    const list = this.#topics.get(topic) ?? [];
    if (list.includes(subscriber)) {
      return false;
    }
    list.push(subscriber);
    this.#topics.set(topic, list);
    return true;
  }

  /**
   * Removes a subscriber from a topic.
   * @param {Subscriber} subscriber
   * @param {string} topic
   * @returns {boolean} true if it was subscribed
   */
  unsubscribe(subscriber, topic) {
    const list = this.#topics.get(topic);
    const index = list ? list.indexOf(subscriber) : -1;
    if (index === -1) {
      return false;
    }
    list.splice(index, 1);
    return true;
  }

  /**
   * Delivers a message to every subscriber of the topic, in order.
   *
   * Two safety rules:
   * 1. We iterate over a *copy* of the list, so a subscriber that
   *    unsubscribes itself during delivery cannot make us skip the next one.
   * 2. One failing subscriber must not starve the others: errors are
   *    collected and re-thrown together as an `AggregateError` at the end.
   *
   * @param {string} topic
   * @param {unknown} message
   * @returns {number} how many subscribers received the message
   * @throws {AggregateError} if any subscriber threw
   */
  publish(topic, message) {
    const snapshot = [...(this.#topics.get(topic) ?? [])];
    const errors = [];
    for (const subscriber of snapshot) {
      try {
        subscriber.update(topic, message);
      } catch (err) {
        errors.push(err);
      }
    }
    if (errors.length > 0) {
      throw new AggregateError(errors, `${errors.length} subscriber(s) failed on ${topic}`);
    }
    return snapshot.length;
  }

  /**
   * @param {string} topic
   * @returns {number} current number of subscribers
   */
  subscriberCount(topic) {
    return this.#topics.get(topic)?.length ?? 0;
  }
}

/**
 * Convenience subscriber that records `"name:message"` lines into a shared
 * log array (the format used by the fixtures).
 */
export class RecordingSubscriber {
  /**
   * @param {string} name
   * @param {string[]} log array that receives one line per delivery
   */
  constructor(name, log) {
    this.name = name;
    this.log = log;
  }

  /**
   * @param {string} _topic unused
   * @param {unknown} message
   */
  update(_topic, message) {
    this.log.push(`${this.name}:${message}`);
  }
}
