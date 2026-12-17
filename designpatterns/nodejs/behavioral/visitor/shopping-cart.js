/**
 * Visitor pattern: new operations over a shopping cart without editing the
 * item classes.
 *
 * The elements are `Book`, `Electronics` and `Food`. Each has
 * `accept(visitor)`, which calls the visitor method for its own kind
 * (`visitor.visitBook(this)`, ...). That is double dispatch: the item picks
 * the method, the visitor object picks the code.
 *
 * Operations are visitors: `TaxVisitor`, `ShippingVisitor` and
 * `WeightVisitor` (the one "added later", with no change to any item class).
 * The cost is the other direction: a new item kind needs a new method in
 * every visitor. Money is integer cents, weight integer grams. Matches
 * `fixtures/regression/visitor.json`.
 *
 * @module behavioral/visitor/shopping-cart
 *
 * @author Animesh Kumar Dubey
 */

/** Tax rate in percent per kind. */
export const TAX_PERCENT = Object.freeze({ book: 0, electronics: 18, food: 5 });

/** Thrown for an empty name, a negative price or weight, or an unknown kind. */
export class InvalidItemError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'InvalidItemError';
  }
}

/**
 * The visitor interface: one method per item kind. Visitors accumulate their
 * own result, so the methods return nothing.
 * @abstract
 */
export class CartVisitor {
  /** @param {Book} book */
  visitBook(book) {
    throw new Error(`${this.constructor.name} does not handle books (${book.name})`);
  }

  /** @param {Electronics} item */
  visitElectronics(item) {
    throw new Error(`${this.constructor.name} does not handle electronics (${item.name})`);
  }

  /** @param {Food} item */
  visitFood(item) {
    throw new Error(`${this.constructor.name} does not handle food (${item.name})`);
  }
}

/**
 * Common data of every item, validated once so every visitor can trust it.
 * @abstract
 */
export class CartItem {
  /**
   * @param {string} name not empty
   * @param {number} priceCents non-negative integer
   * @param {number} weightGrams non-negative integer
   * @throws {InvalidItemError}
   */
  constructor(name, priceCents, weightGrams) {
    if (new.target === CartItem) throw new TypeError('CartItem is abstract');
    if (typeof name !== 'string' || name === '') throw new InvalidItemError('name must not be empty');
    for (const [label, value] of [['priceCents', priceCents], ['weightGrams', weightGrams]]) {
      if (!Number.isInteger(value) || value < 0) {
        throw new InvalidItemError(`${name}: ${label} must be a non-negative integer, got ${value}`);
      }
    }
    this.name = name;
    this.priceCents = priceCents;
    this.weightGrams = weightGrams;
    Object.freeze(this);
  }

  /**
   * Calls the visitor method for this item's kind (the double-dispatch step).
   * @abstract
   * @param {CartVisitor} visitor
   */
  accept(visitor) {
    throw new Error(`accept not implemented for ${visitor.constructor.name}`);
  }
}

/** A book: no tax, cheap shipping. */
export class Book extends CartItem {
  /** @param {CartVisitor} visitor */
  accept(visitor) {
    visitor.visitBook(this);
  }
}

/** An electronics item: full tax, shipping by the started kilogram. */
export class Electronics extends CartItem {
  /** @param {CartVisitor} visitor */
  accept(visitor) {
    visitor.visitElectronics(this);
  }
}

/** A food item: reduced tax, shipping by the started 100 g with a minimum. */
export class Food extends CartItem {
  /** @param {CartVisitor} visitor */
  accept(visitor) {
    visitor.visitFood(this);
  }
}

const KINDS = new Map([['book', Book], ['electronics', Electronics], ['food', Food]]);

/**
 * Creates an item by kind name.
 * @param {"book" | "electronics" | "food"} kind
 * @param {string} name
 * @param {number} priceCents
 * @param {number} weightGrams
 * @returns {CartItem}
 * @throws {InvalidItemError} for an unknown kind or invalid data
 */
export function createItem(kind, name, priceCents, weightGrams) {
  const Kind = KINDS.get(kind); // a Map, so "constructor" or "__proto__" are not kinds
  if (!Kind) throw new InvalidItemError(`unknown item kind: ${kind}`);
  return new Kind(name, priceCents, weightGrams);
}

/** The object structure: holds items and walks a visitor over them in order. */
export class ShoppingCart {
  /** @type {CartItem[]} */
  #items = [];

  /**
   * Appends an item.
   * @param {CartItem} item
   * @returns {ShoppingCart} this cart, for chaining
   */
  add(item) {
    if (!(item instanceof CartItem)) throw new TypeError('item must be a CartItem');
    this.#items.push(item);
    return this;
  }

  /** @returns {CartItem[]} a copy of the items, in insertion order */
  items() {
    return [...this.#items];
  }

  /**
   * Lets `visitor` see every item, in insertion order.
   * @param {CartVisitor} visitor
   */
  accept(visitor) {
    for (const item of this.#items) item.accept(visitor);
  }
}

// Integer "round half up": add half the divisor before dividing.
const percentHalfUp = (amount, percent) => Math.floor((amount * percent + 50) / 100);

/**
 * Tax per item: book 0 %, electronics 18 %, food 5 %, rounded half up per
 * item. Rounding each item (not the sum) is what a till does: two 10-cent
 * food items pay 1 + 1 cents, not round(0.5 + 0.5) = 1.
 */
export class TaxVisitor extends CartVisitor {
  #amounts = [];

  /** @param {Book} book */
  visitBook(book) {
    this.#amounts.push(percentHalfUp(book.priceCents, TAX_PERCENT.book));
  }

  /** @param {Electronics} item */
  visitElectronics(item) {
    this.#amounts.push(percentHalfUp(item.priceCents, TAX_PERCENT.electronics));
  }

  /** @param {Food} item */
  visitFood(item) {
    this.#amounts.push(percentHalfUp(item.priceCents, TAX_PERCENT.food));
  }

  /** @returns {number[]} the tax of each visited item, in visit order */
  perItemCents() {
    return [...this.#amounts];
  }

  /** @returns {number} the sum of the already rounded item taxes */
  totalCents() {
    return this.#amounts.reduce((a, b) => a + b, 0);
  }
}

/**
 * Shipping per item: book 199 up to 500 g, else 399; electronics 499 plus 100
 * per started kilogram; food 25 per started 100 g, at least 150.
 */
export class ShippingVisitor extends CartVisitor {
  #amounts = [];

  /** @param {Book} book */
  visitBook(book) {
    this.#amounts.push(book.weightGrams <= 500 ? 199 : 399);
  }

  /** @param {Electronics} item */
  visitElectronics(item) {
    this.#amounts.push(499 + 100 * Math.ceil(item.weightGrams / 1000));
  }

  /** @param {Food} item */
  visitFood(item) {
    this.#amounts.push(Math.max(150, 25 * Math.ceil(item.weightGrams / 100)));
  }

  /** @returns {number[]} the shipping cost of each visited item, in visit order */
  perItemCents() {
    return [...this.#amounts];
  }

  /** @returns {number} the sum of the item shipping costs */
  totalCents() {
    return this.#amounts.reduce((a, b) => a + b, 0);
  }
}

/** Total weight: an operation added without touching any item class. */
export class WeightVisitor extends CartVisitor {
  #grams = 0;

  /** @param {Book} book */
  visitBook(book) {
    this.#grams += book.weightGrams;
  }

  /** @param {Electronics} item */
  visitElectronics(item) {
    this.#grams += item.weightGrams;
  }

  /** @param {Food} item */
  visitFood(item) {
    this.#grams += item.weightGrams;
  }

  /** @returns {number} weight of everything visited, in grams */
  totalGrams() {
    return this.#grams;
  }
}

/**
 * Runnable demo: one cart of a book, a laptop and coffee is visited by three
 * different visitors (tax, shipping, weight). The item classes never change;
 * each new calculation is a new visitor. Also shows a visitor over an empty
 * cart, a visitor that does not handle a kind, and the item errors.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/visitor/shopping-cart.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Visitor: tax, shipping and weight over a cart ==');
  const cart = new ShoppingCart()
    .add(createItem('book', 'Dune', 1999, 400))
    .add(createItem('electronics', 'Laptop', 99_900, 1800))
    .add(createItem('food', 'Coffee', 1250, 1000));
  console.log(`cart -> ${cart.items().map((i) => `${i.constructor.name} ${i.name} ${i.priceCents}c ${i.weightGrams}g`).join('; ')}`);
  // Double dispatch: item.accept(visitor) calls the visitXxx method for its own kind.
  const tax = new TaxVisitor();
  cart.accept(tax);
  console.log(`TaxVisitor -> per item [${tax.perItemCents().join(', ')}] total ${tax.totalCents()} cents (rates ${JSON.stringify(TAX_PERCENT)})`);
  const shipping = new ShippingVisitor();
  cart.accept(shipping);
  console.log(`ShippingVisitor -> per item [${shipping.perItemCents().join(', ')}] total ${shipping.totalCents()} cents`);
  const weight = new WeightVisitor();
  cart.accept(weight);
  console.log(`WeightVisitor -> ${weight.totalGrams()} g`);
  const emptyTax = new TaxVisitor();
  new ShoppingCart().accept(emptyTax);
  console.log(`TaxVisitor on an empty cart -> ${emptyTax.totalCents()} cents`);
  // A new operation is a new visitor; one that skips a kind fails loudly.
  class BookCounter extends CartVisitor {
    count = 0;
    visitBook() {
      this.count += 1;
    }
  }
  try {
    cart.accept(new BookCounter());
  } catch (err) {
    console.log(`BookCounter over the cart -> error: ${err.name}: ${err.message}`);
  }
  try {
    createItem('toy', 'Yo-yo', 300, 50);
  } catch (err) {
    console.log(`createItem('toy', ...) -> error: ${err.name}: ${err.message}`);
  }
  try {
    createItem('food', 'Tea', -1, 100);
  } catch (err) {
    console.log(`createItem('food', 'Tea', -1, 100) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
