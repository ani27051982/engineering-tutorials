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

/**
 * Runnable demo: two subscribers listen on `order.created`, one on
 * `order.shipped`; publishing notifies exactly the subscribers of that
 * topic in subscription order. Shows duplicate subscription being ignored,
 * unsubscribe, a topic with no subscribers, and a failing subscriber that
 * does not stop the others (its error comes back in an `AggregateError`).
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/observer/event-bus.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Observer: EventBus ==');
  const log = [];
  const billing = new RecordingSubscriber('billing', log);
  const email = new RecordingSubscriber('email', log);
  const bus = new EventBus();
  bus.subscribe(billing, 'order.created');
  bus.subscribe(email, 'order.created');
  bus.subscribe(email, 'order.shipped');
  console.log(`subscribe(billing, 'order.created') again -> ${bus.subscribe(billing, 'order.created')} (already subscribed)`);
  console.log(`publish('order.created', 'A-1') -> notified ${bus.publish('order.created', 'A-1')}; log [${log.join(', ')}]`);
  log.length = 0;
  console.log(`publish('order.shipped', 'A-1') -> notified ${bus.publish('order.shipped', 'A-1')}; log [${log.join(', ')}]`);
  console.log(`publish('order.cancelled', 'A-1') -> notified ${bus.publish('order.cancelled', 'A-1')}`);
  console.log(`unsubscribe(billing, 'order.created') -> ${bus.unsubscribe(billing, 'order.created')}, count now ${bus.subscriberCount('order.created')}`);
  const broken = { update: () => { throw new Error('mail server down'); } };
  bus.subscribe(broken, 'order.created');
  log.length = 0;
  try {
    bus.publish('order.created', 'A-2');
  } catch (err) {
    // email still ran: one failing subscriber must not starve the rest.
    console.log(`publish with a failing subscriber -> error: ${err.name}: ${err.message} [${err.errors.map((e) => e.message).join(', ')}]; log [${log.join(', ')}]`);
  }
  try {
    bus.subscribe({}, 'order.created');
  } catch (err) {
    console.log(`subscribe({}) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
