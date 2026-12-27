/**
 * State pattern: an order's behaviour depends on its lifecycle state, and
 * each state is its own object instead of one big `switch`.
 *
 *     NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
 *      |            |
 *      +--cancel----+--cancel--> CANCELLED
 *
 * Each state object answers the events it allows by returning the next
 * state; the base class rejects everything else. Adding a state (say
 * RETURNED) means adding a class, and the compiler-free JS equivalent of
 * "exhaustiveness" is that every unknown event falls through to the base
 * class and fails loudly.
 *
 * Invalid events throw {@link InvalidTransitionError} and leave the state
 * unchanged (matches `fixtures/regression/state.json`).
 *
 * @module behavioral/state/order-state
 *
 * @author Animesh Kumar Dubey
 */

/** Events an order understands. */
export const ORDER_EVENTS = Object.freeze(['pay', 'ship', 'deliver', 'cancel']);

/** Thrown when an event is not allowed in the current state. */
export class InvalidTransitionError extends Error {
  /**
   * @param {string} state
   * @param {string} event
   */
  constructor(state, event) {
    super(`cannot ${event} an order that is ${state}`);
    this.name = 'InvalidTransitionError';
    this.state = state;
    this.event = event;
  }
}

/**
 * Base state: every event is invalid unless a subclass overrides it.
 * States hold no per-order data, so one shared frozen instance per state is enough.
 */
export class OrderState {
  /** @returns {string} upper-case state name */
  get name() {
    throw new Error('not implemented');
  }

  /** @returns {OrderState} next state @throws {InvalidTransitionError} */
  pay() {
    throw new InvalidTransitionError(this.name, 'pay');
  }

  /** @returns {OrderState} next state @throws {InvalidTransitionError} */
  ship() {
    throw new InvalidTransitionError(this.name, 'ship');
  }

  /** @returns {OrderState} next state @throws {InvalidTransitionError} */
  deliver() {
    throw new InvalidTransitionError(this.name, 'deliver');
  }

  /** @returns {OrderState} next state @throws {InvalidTransitionError} */
  cancel() {
    throw new InvalidTransitionError(this.name, 'cancel');
  }

  /** @returns {boolean} true when no event can leave this state */
  get isTerminal() {
    return false;
  }
}

/** Freshly created, unpaid. */
class NewState extends OrderState {
  get name() {
    return 'NEW';
  }

  pay() {
    return STATES.PAID;
  }

  cancel() {
    return STATES.CANCELLED;
  }
}

/** Paid, waiting for shipment. */
class PaidState extends OrderState {
  get name() {
    return 'PAID';
  }

  ship() {
    return STATES.SHIPPED;
  }

  cancel() {
    return STATES.CANCELLED;
  }
}

/** Handed to the carrier; can no longer be cancelled. */
class ShippedState extends OrderState {
  get name() {
    return 'SHIPPED';
  }

  deliver() {
    return STATES.DELIVERED;
  }
}

/** Terminal: delivered. */
class DeliveredState extends OrderState {
  get name() {
    return 'DELIVERED';
  }

  get isTerminal() {
    return true;
  }
}

/** Terminal: cancelled. */
class CancelledState extends OrderState {
  get name() {
    return 'CANCELLED';
  }

  get isTerminal() {
    return true;
  }
}

/** The shared state instances, by name. */
export const STATES = Object.freeze({
  NEW: Object.freeze(new NewState()),
  PAID: Object.freeze(new PaidState()),
  SHIPPED: Object.freeze(new ShippedState()),
  DELIVERED: Object.freeze(new DeliveredState()),
  CANCELLED: Object.freeze(new CancelledState()),
});

/** The context: an order that delegates every event to its current state. */
export class Order {
  /** @type {OrderState} */
  #state = STATES.NEW;

  /** @param {string} id order id */
  constructor(id) {
    this.id = id;
    /** @type {string[]} every state entered, starting with NEW */
    this.history = ['NEW'];
  }

  /** @returns {string} current state name */
  get state() {
    return this.#state.name;
  }

  /**
   * Applies an event by name.
   * @param {string} event one of {@link ORDER_EVENTS}
   * @returns {string} the new state name
   * @throws {InvalidTransitionError} when the event is not allowed (state unchanged)
   */
  apply(event) {
    if (!ORDER_EVENTS.includes(event)) {
      throw new InvalidTransitionError(this.state, event);
    }
    // Compute the next state first; only assign after it succeeded, so an
    // exception can never leave the order half-transitioned.
    const next = this.#state[event]();
    this.#state = next;
    this.history.push(next.name);
    return next.name;
  }

  /** @returns {string} */
  pay() {
    return this.apply('pay');
  }

  /** @returns {string} */
  ship() {
    return this.apply('ship');
  }

  /** @returns {string} */
  deliver() {
    return this.apply('deliver');
  }

  /** @returns {string} */
  cancel() {
    return this.apply('cancel');
  }

  /**
   * Memento used by undoable commands: an opaque token for the current state.
   * @returns {string}
   */
  snapshot() {
    return this.#state.name;
  }

  /**
   * Restores a state captured by {@link Order#snapshot}. Bypasses the
   * transition rules on purpose: it is an *undo*, not a business event.
   * @param {string} token value returned by `snapshot()`
   */
  restore(token) {
    const state = Object.hasOwn(STATES, token) ? STATES[token] : undefined;
    if (!state) {
      throw new RangeError(`unknown state: ${token}`);
    }
    this.#state = state;
    this.history.push(state.name);
  }
}

/**
 * Runnable demo: walks one order through its happy path (pay, ship,
 * deliver), cancels a second order before shipping, and shows that an
 * illegal event (shipping an unpaid order, cancelling a shipped one, or an
 * unknown event name) throws without changing the state. Ends with
 * `snapshot()` / `restore()`, the hook the command integration test uses.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/state/order-state.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== State: order lifecycle ==');
  const order = new Order('A-1');
  console.log(`new Order('A-1') -> ${order.state}`);
  try {
    order.ship();
  } catch (err) {
    // The NEW state object refuses `ship`, and the order keeps its state.
    console.log(`ship() while NEW -> error: ${err.name}: ${err.message} (still ${order.state})`);
  }
  for (const event of ['pay', 'ship', 'deliver']) {
    console.log(`${event}() -> ${order.apply(event)}`);
  }
  console.log(`history -> [${order.history.join(' > ')}], terminal ${STATES[order.state].isTerminal}`);
  try {
    order.cancel();
  } catch (err) {
    console.log(`cancel() while DELIVERED -> error: ${err.name}: ${err.message}`);
  }
  const second = new Order('A-2');
  second.pay();
  console.log(`A-2 pay(), cancel() -> ${second.cancel()}, history [${second.history.join(' > ')}]`);
  try {
    second.apply('refund');
  } catch (err) {
    console.log(`apply('refund') -> error: ${err.name}: ${err.message}`);
  }
  const third = new Order('A-3');
  third.pay();
  const token = third.snapshot();
  third.ship();
  third.restore(token);
  console.log(`A-3 pay, snapshot, ship, restore -> ${third.state}`);
  try {
    third.restore('LOST');
  } catch (err) {
    console.log(`restore('LOST') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
