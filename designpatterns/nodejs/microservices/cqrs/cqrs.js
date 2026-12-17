/**
 * CQRS (Command Query Responsibility Segregation) for a product catalogue.
 *
 * Writes and reads have different needs. The write side must enforce rules
 * ("price must be positive", "stock cannot go below zero"); the read side
 * wants a list that is cheap to show ("all kitchen products with price and an
 * in-stock flag"). So there are two models:
 *
 * - {@link CatalogWriteModel} validates commands against its own state and
 *   records what happened as events in an append-only log.
 * - {@link ProductListView} is a denormalised read model, changed only by
 *   {@link CatalogProjector}, which applies events it has not seen yet.
 *
 * The read side is eventually consistent: after a command the view shows the
 * old data until `project()` runs. The step is explicit so tests can observe
 * the stale read; in production a background worker runs it continuously.
 *
 * @module microservices/cqrs/cqrs
 *
 * @author Animesh Kumar Dubey
 */

/** The write model refused a command; no event was recorded. */
export class CommandRejectedError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'CommandRejectedError';
  }
}

/** A product was added (stock starts at 0). */
export class ProductCreated {
  /**
   * @param {number} position @param {string} sku @param {string} name
   * @param {string} category @param {number} priceCents
   */
  constructor(position, sku, name, category, priceCents) {
    Object.assign(this, { position, sku, name, category, priceCents });
    Object.freeze(this);
  }
}

/** A product's price was set. */
export class PriceChanged {
  /** @param {number} position @param {string} sku @param {number} priceCents */
  constructor(position, sku, priceCents) {
    Object.assign(this, { position, sku, priceCents });
    Object.freeze(this);
  }
}

/** Stock changed by `delta`; `quantity` is the level afterwards. */
export class StockAdjusted {
  /** @param {number} position @param {string} sku @param {number} delta @param {number} quantity */
  constructor(position, sku, delta, quantity) {
    Object.assign(this, { position, sku, delta, quantity });
    Object.freeze(this);
  }
}

/** @typedef {ProductCreated | PriceChanged | StockAdjusted} CatalogEvent */

/** Validates commands and appends the resulting events. */
export class CatalogWriteModel {
  /** @type {Map<string, {priceCents: number, stock: number}>} only what validation needs */
  #products = new Map();
  /** @type {CatalogEvent[]} position n is index n - 1 */
  #events = [];

  /**
   * Adds a product with stock 0.
   * @param {string} sku @param {string} name @param {string} category @param {number} priceCents
   * @throws {CommandRejectedError} for an empty sku/name/category, a price <= 0 or a known sku
   */
  createProduct(sku, name, category, priceCents) {
    if (!sku || !name || !category) throw new CommandRejectedError('sku, name and category are required');
    requirePositivePrice(priceCents);
    if (this.#products.has(sku)) throw new CommandRejectedError(`product ${sku} already exists`);
    this.#products.set(sku, { priceCents, stock: 0 });
    this.#events.push(new ProductCreated(this.#nextPosition(), sku, name, category, priceCents));
  }

  /**
   * Sets a new price (the same price is accepted and recorded).
   * @param {string} sku @param {number} priceCents
   * @throws {CommandRejectedError} for an unknown sku or a price <= 0
   */
  changePrice(sku, priceCents) {
    const product = this.#product(sku);
    requirePositivePrice(priceCents);
    product.priceCents = priceCents;
    this.#events.push(new PriceChanged(this.#nextPosition(), sku, priceCents));
  }

  /**
   * Adds (positive) or removes (negative) stock.
   * @param {string} sku @param {number} delta
   * @throws {CommandRejectedError} for an unknown sku, `delta === 0` or stock going below 0
   */
  adjustStock(sku, delta) {
    const product = this.#product(sku);
    if (delta === 0) throw new CommandRejectedError('delta must not be 0');
    if (product.stock + delta < 0) throw new CommandRejectedError(`only ${product.stock} of ${sku} in stock`);
    product.stock += delta;
    this.#events.push(new StockAdjusted(this.#nextPosition(), sku, delta, product.stock));
  }

  /**
   * Events with a position greater than `position`, oldest first.
   * @param {number} position
   * @returns {CatalogEvent[]}
   */
  eventsAfter(position) {
    return this.#events.slice(Math.max(position, 0));
  }

  /** @returns {number} position of the newest event (0 when there is none) */
  lastPosition() {
    return this.#events.length;
  }

  #nextPosition() {
    return this.#events.length + 1;
  }

  #product(sku) {
    const product = this.#products.get(sku);
    if (!product) throw new CommandRejectedError(`unknown product ${sku}`);
    return product;
  }
}

function requirePositivePrice(priceCents) {
  if (priceCents <= 0) throw new CommandRejectedError('price must be positive');
}

/**
 * One line of the product list, ready to display.
 * @typedef {{sku: string, name: string, priceCents: number, inStock: boolean}} ProductRow
 */

/** The read model: product rows grouped by category, updated only by events. */
export class ProductListView {
  /** @type {Map<string, Map<string, ProductRow>>} category -> sku -> row: shaped for the query */
  #byCategory = new Map();
  /** @type {Map<string, string>} sku -> category */
  #categoryOf = new Map();
  #checkpoint = 0;

  /**
   * Folds one event into the view and moves the checkpoint to its position.
   * @param {CatalogEvent} event
   */
  apply(event) {
    if (event instanceof ProductCreated) {
      this.#categoryOf.set(event.sku, event.category);
      if (!this.#byCategory.has(event.category)) this.#byCategory.set(event.category, new Map());
      this.#byCategory.get(event.category).set(event.sku, Object.freeze({
        sku: event.sku, name: event.name, priceCents: event.priceCents, inStock: false,
      }));
    } else if (event instanceof PriceChanged) {
      this.#update(event.sku, { priceCents: event.priceCents });
    } else if (event instanceof StockAdjusted) {
      // The event carries the resulting level, so the view needs no stock arithmetic.
      this.#update(event.sku, { inStock: event.quantity > 0 });
    } else {
      throw new TypeError(`unknown event ${event}`);
    }
    this.#checkpoint = event.position;
  }

  /**
   * Rows of `category` sorted by sku; empty for an unknown category.
   * @param {string} category
   * @returns {ProductRow[]}
   */
  listCategory(category) {
    const rows = this.#byCategory.get(category) ?? new Map();
    return [...rows.keys()].sort(compareStrings).map((sku) => rows.get(sku));
  }

  /** @returns {string[]} every category with at least one product, sorted */
  categories() {
    return [...this.#byCategory.entries()].filter(([, rows]) => rows.size > 0).map(([c]) => c).sort(compareStrings);
  }

  /** @returns {number} position of the last applied event */
  checkpoint() {
    return this.#checkpoint;
  }

  #update(sku, changes) {
    const rows = this.#byCategory.get(this.#categoryOf.get(sku));
    rows.set(sku, Object.freeze({ ...rows.get(sku), ...changes }));
  }
}

// Plain code-unit order, the same as Python's sorted() on ASCII skus
// (localeCompare would sort case-insensitively on some systems).
function compareStrings(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** Copies new events from the write model's log into the read model. */
export class CatalogProjector {
  #writeModel;
  #view;

  /** @param {CatalogWriteModel} writeModel @param {ProductListView} view */
  constructor(writeModel, view) {
    this.#writeModel = writeModel;
    this.#view = view;
  }

  /**
   * Applies every event after the view's checkpoint. Reading from the
   * checkpoint, not from the start, is what makes a second call apply nothing.
   * @returns {number} events applied
   */
  project() {
    const events = this.#writeModel.eventsAfter(this.#view.checkpoint());
    for (const event of events) this.#view.apply(event);
    return events.length;
  }

  /** @returns {number} how many events the view has not seen yet */
  lag() {
    return this.#writeModel.lastPosition() - this.#view.checkpoint();
  }
}

/**
 * Runnable demo: commands go to the write model, which validates them and
 * records events; queries go to a separate list view shaped for the
 * catalog page. Until the projector runs, the view is stale and `lag()`
 * says by how much; after `project()` it catches up, and running it again
 * applies nothing. Ends with commands the write model rejects.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/cqrs/cqrs.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== CQRS: write model, projector, list view ==');
  const catalog = new CatalogWriteModel();
  const view = new ProductListView();
  const projector = new CatalogProjector(catalog, view);
  const list = (category) => JSON.stringify(view.listCategory(category));
  catalog.createProduct('p2', 'Teapot', 'kitchen', 3500);
  catalog.createProduct('p1', 'Mug', 'kitchen', 1200);
  catalog.createProduct('b1', 'Notebook', 'office', 800);
  // The read side is eventually consistent: it has not seen these events yet.
  console.log(`3 creates, before project -> kitchen ${list('kitchen')}, lag ${projector.lag()}`);
  console.log(`project() -> applied ${projector.project()}; lag ${projector.lag()}`);
  console.log(`listCategory('kitchen') -> ${list('kitchen')} (sorted by sku)`);
  catalog.adjustStock('p1', 5);
  catalog.changePrice('p1', 1100);
  console.log(`adjustStock(p1, +5), changePrice(p1, 1100), project() -> applied ${projector.project()}; p1 ${JSON.stringify(view.listCategory('kitchen')[0])}`);
  catalog.adjustStock('p1', -5);
  projector.project();
  console.log(`adjustStock(p1, -5), project() -> p1 inStock ${view.listCategory('kitchen')[0].inStock}`);
  console.log(`project() again -> applied ${projector.project()} (checkpoint ${view.checkpoint()})`);
  console.log(`categories() -> [${view.categories().join(', ')}]; listCategory('garden') -> ${list('garden')}`);
  const attempts = [
    ["adjustStock('b1', -1)", () => catalog.adjustStock('b1', -1)],
    ["createProduct('p1', ...) again", () => catalog.createProduct('p1', 'Mug', 'kitchen', 1200)],
    ["changePrice('zz', 100)", () => catalog.changePrice('zz', 100)],
    ["changePrice('p1', 0)", () => catalog.changePrice('p1', 0)],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }
  console.log(`rejected commands recorded no events -> lastPosition ${catalog.lastPosition()}`);
}

if (process.argv[1] === import.meta.filename) main();
