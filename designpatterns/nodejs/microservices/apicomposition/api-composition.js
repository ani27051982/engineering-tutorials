/**
 * API Composition pattern: answer one query by calling several services and
 * joining the results in memory.
 *
 * In Node the fan-out is real: {@link ApiComposer#compose} starts every part
 * before awaiting any of them (`Promise.allSettled`), so the latency is the
 * slowest call, not the sum. Two rules keep it predictable:
 *
 * - **Every part is called exactly once**, in registration order, whatever
 *   happens to the others; failures are judged after all calls settled.
 * - **Required vs optional.** A failed required part rejects with
 *   {@link CompositionError} naming the first failed required part. A failed
 *   optional part gives a partial result: it is absent from `values` and
 *   listed in `errors`.
 *
 * Behaviour matches `fixtures/regression/apicomposition.json`.
 *
 * @module microservices/apicomposition/api-composition
 *
 * @author Animesh Kumar Dubey
 */

/** A required part failed, so the whole composition failed. */
export class CompositionError extends Error {
  /**
   * @param {string} part the first failed required part
   * @param {unknown} cause the downstream error
   */
  constructor(part, cause) {
    super(`required part "${part}" failed: ${cause instanceof Error ? cause.message : String(cause)}`, { cause });
    this.name = 'CompositionError';
    this.part = part;
  }
}

/**
 * @typedef {object} PartFailure
 * @property {string} part
 * @property {string} message
 */

/**
 * @typedef {object} Composition
 * @property {Map<string, any>} values values by part name, in part order (failed optional parts absent)
 * @property {PartFailure[]} errors failed optional parts, in part order
 */

/** Generic composer: register parts, then compose them. */
export class ApiComposer {
  /** @type {Array<{name: string, required: boolean, fetch: () => any}>} */
  #parts = [];

  /**
   * Adds a part.
   * @param {string} name unique part name
   * @param {boolean} required whether a failure fails the whole composition
   * @param {() => any} fetch calls one downstream service (sync or async)
   * @returns {this}
   * @throws {Error} for a duplicate name
   */
  addPart(name, required, fetch) {
    if (this.#parts.some((p) => p.name === name)) {
      throw new Error(`duplicate part "${name}"`);
    }
    this.#parts.push({ name, required, fetch });
    return this;
  }

  /**
   * Calls every part (concurrently), then judges the failures.
   * @returns {Promise<Composition>}
   * @throws {CompositionError} (as a rejection) naming the first failed required part
   */
  async compose() {
    // The async wrapper turns a synchronous throw into a rejection, so one
    // throwing fetch cannot stop the parts after it from being started.
    const settled = await Promise.allSettled(this.#parts.map(async (p) => p.fetch()));
    const values = new Map();
    const errors = [];
    for (const [i, outcome] of settled.entries()) {
      const part = this.#parts[i];
      if (outcome.status === 'fulfilled') {
        values.set(part.name, outcome.value);
      } else if (part.required) {
        throw new CompositionError(part.name, outcome.reason);
      } else {
        errors.push({ part: part.name, message: outcome.reason?.message ?? String(outcome.reason) });
      }
    }
    return { values, errors };
  }
}

/**
 * @typedef {object} OrderLine
 * @property {string} sku
 * @property {number} quantity
 * @property {number} unitPriceCents
 */

/**
 * @typedef {object} OrderDetails
 * @property {string} orderId
 * @property {string} userName from the user service
 * @property {OrderLine[]} items from the order service
 * @property {number} totalCents sum of quantity x unit price
 * @property {number} itemCount sum of quantities
 * @property {string[] | null} recommendations null when that optional part failed; [] is a success
 * @property {string[]} errors names of the optional parts that failed
 */

/**
 * The order-details endpoint: user (required) + order (required) +
 * recommendations (optional).
 */
export class OrderDetailsComposer {
  #users;
  #orders;
  #recommendations;

  /**
   * @param {{getUser(userId: string): any}} users returns `{id, name}` (or a promise of it)
   * @param {{getOrder(orderId: string): any}} orders returns `{id, userId, items}`
   * @param {{recommend(userId: string): any}} recommendations returns an array of skus
   */
  constructor(users, orders, recommendations) {
    this.#users = users;
    this.#orders = orders;
    this.#recommendations = recommendations;
  }

  /**
   * Composes the details of an order. The three calls are independent (each
   * needs only the request's ids), which is what allows the parallel fan-out.
   * @param {string} userId
   * @param {string} orderId
   * @returns {Promise<OrderDetails>}
   * @throws {CompositionError} (as a rejection) when the user or the order
   *     cannot be fetched, or the order belongs to another user
   */
  async getOrderDetails(userId, orderId) {
    const ownOrder = async () => {
      const order = await this.#orders.getOrder(orderId);
      // Order ids can be guessed, so being signed in is not enough. The answer
      // is the same as for an unknown order: it must not confirm the id exists.
      if (order.userId !== userId) throw new Error(`no order ${orderId}`);
      return order;
    };
    const { values, errors } = await new ApiComposer()
      .addPart('user', true, () => this.#users.getUser(userId))
      .addPart('order', true, ownOrder)
      .addPart('recommendations', false, () => this.#recommendations.recommend(userId))
      .compose();
    const order = values.get('order');
    return {
      orderId,
      userName: values.get('user').name,
      items: [...order.items],
      totalCents: order.items.reduce((sum, l) => sum + l.quantity * l.unitPriceCents, 0),
      itemCount: order.items.reduce((sum, l) => sum + l.quantity, 0),
      recommendations: values.has('recommendations') ? [...values.get('recommendations')] : null,
      errors: errors.map((e) => e.part),
    };
  }
}

/**
 * Runnable demo: one "order details" endpoint fans out to three in-process
 * services at once (users, orders, recommendations) and joins the answers.
 * When the optional recommendations service fails the response is still
 * served, with `recommendations: null` and the failed part listed; when a
 * required part fails the whole call rejects with `CompositionError`. Also
 * shows the generic `ApiComposer` running its fetches concurrently.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/apicomposition/api-composition.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== API Composition: order details from three services ==');
  const users = { getUser: async (id) => ({ id, name: 'Ada' }) };
  const orders = {
    getOrder: async (id) => {
      if (id === 'o-404') throw new Error(`order ${id} not found`);
      return {
        id,
        userId: 'u-1',
        items: [
          { sku: 'book', quantity: 2, unitPriceCents: 1500 },
          { sku: 'pen', quantity: 3, unitPriceCents: 250 },
        ],
      };
    },
  };
  let recommendationsUp = true;
  const recommendations = {
    recommend: async () => {
      if (!recommendationsUp) throw new Error('recommendations down');
      return ['notebook', 'ink'];
    },
  };
  const composer = new OrderDetailsComposer(users, orders, recommendations);
  const show = (d) =>
    `${d.userName} ${d.orderId}: ${d.itemCount} items, ${d.totalCents} cents, recommendations ${JSON.stringify(d.recommendations)}, errors [${d.errors.join(', ')}]`;
  console.log(`all up -> ${show(await composer.getOrderDetails('u-1', 'o-1'))}`);
  recommendationsUp = false;
  // An optional part degrades the response instead of failing it.
  console.log(`recommendations down -> ${show(await composer.getOrderDetails('u-1', 'o-1'))}`);
  try {
    await composer.getOrderDetails('u-1', 'o-404');
  } catch (err) {
    console.log(`required order missing -> error: ${err.name}: ${err.message} (part ${err.part})`);
  }

  // The generic composer starts every fetch before awaiting any of them.
  const started = [];
  const part = (name, value) => async () => {
    started.push(name);
    await Promise.resolve();
    return value;
  };
  const { values, errors } = await new ApiComposer()
    .addPart('price', true, part('price', 999))
    .addPart('stock', true, part('stock', 4))
    .addPart('reviews', false, () => {
      started.push('reviews');
      throw new Error('reviews timed out');
    })
    .compose();
  console.log(`ApiComposer started [${started.join(', ')}] -> values ${JSON.stringify(Object.fromEntries(values))}, errors ${JSON.stringify(errors)}`);
  try {
    new ApiComposer().addPart('a', true, () => 1).addPart('a', false, () => 2);
  } catch (err) {
    console.log(`addPart('a') twice -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
