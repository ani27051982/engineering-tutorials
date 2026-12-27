/**
 * Transactional Outbox pattern.
 *
 * Problem: a service must save an order *and* tell other services about it.
 * Writing to the database and then publishing to a broker are two separate
 * operations; a crash between them either loses the event or announces an
 * order that was never saved.
 *
 * Solution: write the event into an `outbox` table *in the same database
 * transaction* as the order. A separate relay later reads pending outbox rows,
 * publishes them and marks them sent. Delivery becomes "at least once"
 * (the relay may publish, then crash before marking), so consumers must be
 * idempotent: {@link IdempotentConsumer} drops events whose id it has seen.
 *
 * Everything here is in memory and synchronous where a real system would use
 * a database, which keeps the moving parts visible.
 *
 * @module microservices/outbox/outbox
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} OutboxEvent
 * @property {string} id unique event id ("evt-1", ...)
 * @property {number} sequence insertion order, used to publish in order
 * @property {string} type e.g. "OrderPlaced"
 * @property {object} payload event data
 * @property {"PENDING" | "SENT"} status
 * @property {number} attempts publish attempts so far
 */

/** Thrown by the fault injector to simulate a failing write. */
export class WriteFailedError extends Error {
  /** @param {string} operation which write failed */
  constructor(operation) {
    super(`write failed: ${operation}`);
    this.name = 'WriteFailedError';
  }
}

/**
 * In-memory "database" with an orders table and an outbox table.
 */
export class OrderStore {
  /** @type {Map<string, object>} */
  #orders = new Map();
  /** @type {OutboxEvent[]} */
  #outbox = [];
  #nextEvent = 1;
  #faultInjector;

  /**
   * @param {{faultInjector?: (operation: "saveOrder" | "appendEvent") => void}} [options]
   *   called before each write; throw from it to simulate a failure
   */
  constructor({ faultInjector = () => {} } = {}) {
    this.#faultInjector = faultInjector;
  }

  /**
   * Runs `work` atomically: if it throws, every change it made is rolled
   * back (here by restoring a snapshot taken before it started).
   * @template T
   * @param {(tx: {saveOrder(order: object): void, appendEvent(type: string, payload: object): OutboxEvent}) => T} work
   * @returns {T}
   */
  transaction(work) {
    const ordersBefore = new Map(this.#orders);
    const outboxLength = this.#outbox.length;
    const nextEventBefore = this.#nextEvent;
    const tx = {
      saveOrder: (order) => {
        this.#faultInjector('saveOrder');
        if (this.#orders.has(order.id)) {
          throw new Error(`duplicate order id: ${order.id}`);
        }
        this.#orders.set(order.id, { ...order });
      },
      appendEvent: (type, payload) => {
        this.#faultInjector('appendEvent');
        const event = {
          id: `evt-${this.#nextEvent}`,
          sequence: this.#nextEvent,
          type,
          payload: { ...payload },
          status: 'PENDING',
          attempts: 0,
        };
        this.#nextEvent += 1;
        this.#outbox.push(event);
        return event;
      },
    };
    try {
      return work(tx);
    } catch (err) {
      this.#orders = ordersBefore;
      this.#outbox.length = outboxLength;
      this.#nextEvent = nextEventBefore;
      throw err;
    }
  }

  /**
   * Saves an order and its "OrderPlaced" event in one transaction.
   * @param {{id: string, customerId: string, totalCents: number}} order
   * @returns {OutboxEvent} the event appended to the outbox
   * @throws {Error} if either write fails (and then neither is kept)
   */
  placeOrder(order) {
    return this.transaction((tx) => {
      tx.saveOrder(order);
      return tx.appendEvent('OrderPlaced', { orderId: order.id, customerId: order.customerId, totalCents: order.totalCents });
    });
  }

  /**
   * @param {string} id
   * @returns {object | undefined} a copy of the order
   */
  getOrder(id) {
    const order = this.#orders.get(id);
    return order ? { ...order } : undefined;
  }

  /** @returns {number} */
  get orderCount() {
    return this.#orders.size;
  }

  /**
   * Pending events in sequence order. These are live rows: the relay marks them.
   * @returns {OutboxEvent[]}
   */
  pendingEvents() {
    return this.#outbox.filter((e) => e.status === 'PENDING').sort((a, b) => a.sequence - b.sequence);
  }

  /** @returns {OutboxEvent[]} copies of every outbox row */
  allEvents() {
    return this.#outbox.map((e) => ({ ...e }));
  }

  /**
   * Marks an event as published.
   * @param {string} eventId
   */
  markSent(eventId) {
    const event = this.#outbox.find((e) => e.id === eventId);
    if (!event) {
      throw new RangeError(`unknown event: ${eventId}`);
    }
    event.status = 'SENT';
  }
}

/**
 * Polls the outbox and publishes pending events in order.
 */
export class OutboxRelay {
  #store;
  #publish;

  /**
   * @param {OrderStore} store
   * @param {(event: OutboxEvent) => unknown | Promise<unknown>} publish sends one event;
   *   throwing (or rejecting) means it was not delivered
   */
  constructor(store, publish) {
    this.#store = store;
    this.#publish = publish;
  }

  /**
   * One relay pass. Stops at the first publish failure so events are never
   * delivered out of order; the failed event stays PENDING for the next run.
   * @returns {Promise<{published: number, failed: boolean, error?: unknown}>}
   */
  async runOnce() {
    let published = 0;
    for (const event of this.#store.pendingEvents()) {
      event.attempts += 1;
      try {
        await this.#publish({ ...event, payload: { ...event.payload } });
      } catch (error) {
        return { published, failed: true, error };
      }
      // Crash window: if the process died right here the event would be
      // published again next run. That is why consumers must be idempotent.
      this.#store.markSent(event.id);
      published += 1;
    }
    return { published, failed: false };
  }
}

/**
 * Wraps a handler so each event id is processed at most once.
 * Implements the observer `update(topic, message)` interface so it can be
 * subscribed directly to an {@link import('../../behavioral/observer/event-bus.js').EventBus}.
 */
export class IdempotentConsumer {
  /** @type {Set<string>} ids already handled (a real system stores these durably) */
  #seen = new Set();
  #handler;

  /**
   * @param {string} name subscriber name
   * @param {(event: OutboxEvent) => void} handler business logic, called once per event id;
   *   synchronous: a returned promise is not awaited, so its rejection would count as a success
   */
  constructor(name, handler) {
    this.name = name;
    this.#handler = handler;
    /** Number of duplicates that were dropped. */
    this.duplicates = 0;
  }

  /**
   * Processes an event unless its id was seen before. The id is recorded only
   * after the handler succeeds, so a failed handling can be retried.
   * @param {OutboxEvent} event
   * @returns {boolean} true if the handler ran
   */
  handle(event) {
    if (this.#seen.has(event.id)) {
      this.duplicates += 1;
      return false;
    }
    this.#handler(event);
    this.#seen.add(event.id);
    return true;
  }

  /**
   * Observer entry point.
   * @param {string} _topic unused
   * @param {OutboxEvent} event
   */
  update(_topic, event) {
    this.handle(event);
  }
}

/**
 * Runnable demo: placing an order writes the order row and its
 * `OrderPlaced` event in one transaction; a failing event write rolls back
 * both, so there is never an order without its event. The relay then
 * publishes pending events in order, stops at a broker failure and resumes
 * on the next run. A replayed event (as after a crash between publish and
 * `markSent`) is ignored by the idempotent consumer. The broker is a plain
 * function, so the demo stays in-process.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/outbox/outbox.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Transactional Outbox: order + event in one transaction ==');
  let failEventWrite = false;
  const store = new OrderStore({
    faultInjector: (op) => {
      if (failEventWrite && op === 'appendEvent') throw new WriteFailedError(op);
    },
  });
  store.placeOrder({ id: 'o1', customerId: 'c1', totalCents: 1000 });
  store.placeOrder({ id: 'o2', customerId: 'c2', totalCents: 2500 });
  console.log(`placeOrder(o1), placeOrder(o2) -> orders ${store.orderCount}, pending events ${store.pendingEvents().map((e) => e.id).join(', ')}`);
  failEventWrite = true;
  try {
    store.placeOrder({ id: 'o3', customerId: 'c3', totalCents: 700 });
  } catch (err) {
    // Rolled back: no order o3 and no event, never one without the other.
    console.log(`placeOrder(o3) with a failing event write -> error: ${err.name}: ${err.message}; getOrder('o3') ${store.getOrder('o3')}, orders ${store.orderCount}`);
  }
  failEventWrite = false;

  const billed = [];
  const billing = new IdempotentConsumer('billing', (event) => billed.push(event.payload.orderId));
  let brokerUp = false;
  const publish = (event) => {
    if (!brokerUp) throw new Error('broker unreachable');
    billing.handle(event);
  };
  const relay = new OutboxRelay(store, publish);
  const first = await relay.runOnce();
  console.log(`relay.runOnce() broker down -> published ${first.published}, failed ${first.failed} (${first.error.message}); pending ${store.pendingEvents().length}`);
  brokerUp = true;
  const second = await relay.runOnce();
  console.log(`relay.runOnce() broker up -> published ${second.published}; billed [${billed.join(', ')}]; pending ${store.pendingEvents().length}`);
  console.log(`events -> ${store.allEvents().map((e) => `${e.id} ${e.type} ${e.status} attempts ${e.attempts}`).join('; ')}`);
  // Simulate the relay crashing after publishing but before markSent: the event goes out again.
  const replay = store.allEvents()[0];
  console.log(`billing.handle(${replay.id} again) -> ${billing.handle(replay)}; duplicates ${billing.duplicates}, billed [${billed.join(', ')}]`);
  console.log(`relay.runOnce() with nothing pending -> published ${(await relay.runOnce()).published}`);
  try {
    store.markSent('evt-99');
  } catch (err) {
    console.log(`markSent('evt-99') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
