/**
 * Decorator pattern: add-ons wrap a beverage and add to its cost and
 * description, one layer at a time.
 *
 * Every decorator has the same interface as the thing it wraps, so
 * `new Whip(new Milk(new Espresso()))` is still "a beverage". This beats a
 * subclass per combination (EspressoWithMilkAndWhip...), which explodes.
 *
 * Prices are integer cents and match `fixtures/regression/decorator.json`.
 *
 * @module structural/decorator/coffee
 *
 * @author Animesh Kumar Dubey
 */

/** Base prices in cents. */
export const BASE_PRICES = Object.freeze({ espresso: 200, house_blend: 150 });

/** Add-on prices in cents. */
export const ADDON_PRICES = Object.freeze({ milk: 50, sugar: 20, whip: 70 });

/** Display names. */
export const DISPLAY_NAMES = Object.freeze({
  espresso: 'Espresso',
  house_blend: 'House Blend',
  milk: 'Milk',
  sugar: 'Sugar',
  whip: 'Whip',
});

/** Thrown for an unknown base or add-on name. */
export class UnknownMenuItemError extends Error {
  /** @param {string} item */
  constructor(item) {
    super(`unknown menu item: ${item}`);
    this.name = 'UnknownMenuItemError';
  }
}

/**
 * Component interface.
 * @abstract
 */
export class Beverage {
  /** @returns {number} price in cents */
  cost() {
    throw new Error('not implemented');
  }

  /** @returns {string} e.g. "Espresso, Milk" */
  description() {
    throw new Error('not implemented');
  }
}

/** Concrete component: espresso. */
export class Espresso extends Beverage {
  /** @returns {number} */
  cost() {
    return BASE_PRICES.espresso;
  }

  /** @returns {string} */
  description() {
    return DISPLAY_NAMES.espresso;
  }
}

/** Concrete component: house blend. */
export class HouseBlend extends Beverage {
  /** @returns {number} */
  cost() {
    return BASE_PRICES.house_blend;
  }

  /** @returns {string} */
  description() {
    return DISPLAY_NAMES.house_blend;
  }
}

/**
 * Base decorator: holds the wrapped beverage and delegates to it. Concrete
 * add-ons only state their own price and name.
 * @abstract
 */
export class AddOn extends Beverage {
  /** @type {Beverage} */
  #inner;

  /** @param {Beverage} inner the beverage being decorated */
  constructor(inner) {
    super();
    if (!(inner instanceof Beverage)) {
      throw new TypeError('an add-on must wrap a Beverage');
    }
    this.#inner = inner;
  }

  /** @returns {number} own price in cents */
  get price() {
    throw new Error('not implemented');
  }

  /** @returns {string} own display name */
  get label() {
    throw new Error('not implemented');
  }

  /** @returns {number} wrapped cost plus this add-on */
  cost() {
    return this.#inner.cost() + this.price;
  }

  /** @returns {string} wrapped description, then this add-on */
  description() {
    return `${this.#inner.description()}, ${this.label}`;
  }
}

/** Milk add-on. */
export class Milk extends AddOn {
  /** @returns {number} */
  get price() {
    return ADDON_PRICES.milk;
  }

  /** @returns {string} */
  get label() {
    return DISPLAY_NAMES.milk;
  }
}

/** Sugar add-on. */
export class Sugar extends AddOn {
  /** @returns {number} */
  get price() {
    return ADDON_PRICES.sugar;
  }

  /** @returns {string} */
  get label() {
    return DISPLAY_NAMES.sugar;
  }
}

/** Whipped cream add-on. */
export class Whip extends AddOn {
  /** @returns {number} */
  get price() {
    return ADDON_PRICES.whip;
  }

  /** @returns {string} */
  get label() {
    return DISPLAY_NAMES.whip;
  }
}

// Maps, not plain objects: `{}['constructor']` finds Object, so it would pass as a menu item.
const BASES = new Map([['espresso', Espresso], ['house_blend', HouseBlend]]);
const ADDONS = new Map([['milk', Milk], ['sugar', Sugar], ['whip', Whip]]);

/**
 * Builds a decorated beverage from menu keys, wrapping add-ons in the given
 * order (so the description lists them in that order).
 * @param {string} base "espresso" or "house_blend"
 * @param {string[]} [addons] e.g. ["milk", "whip"]; repeats allowed
 * @returns {Beverage}
 * @throws {UnknownMenuItemError}
 */
export function makeBeverage(base, addons = []) {
  const BaseClass = BASES.get(base);
  if (!BaseClass) {
    throw new UnknownMenuItemError(base);
  }
  let beverage = new BaseClass();
  for (const addon of addons) {
    const AddOnClass = ADDONS.get(addon);
    if (!AddOnClass) {
      throw new UnknownMenuItemError(addon);
    }
    beverage = new AddOnClass(beverage);
  }
  return beverage;
}

/**
 * Runnable demo: wraps an espresso in add-on decorators one layer at a time,
 * printing the description and cost (integer cents) after each layer, then
 * builds the same kind of order from menu names with `makeBeverage` and shows
 * the errors for an unknown menu item and a decorator that wraps nothing.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node structural/decorator/coffee.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Decorator: coffee add-ons ==');
  const cents = (value) => `${value} cents`;
  let drink = new Espresso();
  console.log(`Espresso -> "${drink.description()}" ${cents(drink.cost())}`);
  // Each decorator is a Beverage that wraps a Beverage, so they stack freely.
  for (const AddOnClass of [Milk, Sugar, Whip]) {
    drink = new AddOnClass(drink);
    console.log(`+ ${AddOnClass.name} -> "${drink.description()}" ${cents(drink.cost())}`);
  }
  const double = makeBeverage('house_blend', ['milk', 'milk']);
  console.log(`makeBeverage('house_blend', ['milk', 'milk']) -> "${double.description()}" ${cents(double.cost())}`);
  const plain = makeBeverage('espresso');
  console.log(`makeBeverage('espresso') (no add-ons) -> "${plain.description()}" ${cents(plain.cost())}`);
  try {
    makeBeverage('espresso', ['caramel']);
  } catch (err) {
    console.log(`makeBeverage('espresso', ['caramel']) -> error: ${err.name}: ${err.message}`);
  }
  try {
    new Milk({ cost: () => 0 });
  } catch (err) {
    console.log(`new Milk(not a Beverage) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
