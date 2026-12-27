/**
 * Strategy pattern: interchangeable pricing rules behind one `price()` method.
 *
 * The checkout ({@link PriceCalculator}) does not know which rule is active;
 * it just asks the current strategy. New rules are new classes, not new
 * branches in a growing `switch`.
 *
 * Money is integer cents throughout. Floating-point maths gives
 * answers like 45 * 0.7 = 31.499999999999996, so never use it for money.
 * Matches `fixtures/regression/strategy.json`.
 *
 * @module behavioral/strategy/pricing-strategy
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown for an unknown strategy name. */
export class UnknownStrategyError extends Error {
  /** @param {string} name */
  constructor(name) {
    super(`unknown pricing strategy: ${name}`);
    this.name = 'UnknownStrategyError';
  }
}

/**
 * Strategy interface.
 * @abstract
 */
export class PricingStrategy {
  /**
   * Total price for `quantity` units.
   * @param {number} unitPriceCents non-negative integer
   * @param {number} quantity non-negative integer
   * @returns {number} total in cents (integer)
   * @throws {RangeError} for invalid input, or a total too large to be exact
   */
  price(unitPriceCents, quantity) {
    validateLine(unitPriceCents, quantity);
    // Above 2^53 a number skips single cents. 100 is the largest factor a percentage uses.
    if (!Number.isSafeInteger(unitPriceCents * quantity * 100)) {
      throw new RangeError(`total of ${quantity} x ${unitPriceCents} cents is too large to be exact`);
    }
    return this.compute(unitPriceCents, quantity);
  }

  /**
   * Strategy-specific maths on already validated input.
   * @protected
   * @param {number} unitPriceCents
   * @param {number} quantity
   * @returns {number}
   */
  compute(unitPriceCents, quantity) {
    throw new Error(`not implemented (${unitPriceCents} x ${quantity})`);
  }
}

/** No discount: unit price times quantity. */
export class RegularPricing extends PricingStrategy {
  /** @inheritdoc */
  compute(unitPriceCents, quantity) {
    return unitPriceCents * quantity;
  }
}

/** A percentage off the whole line, rounded half up to the nearest cent. */
export class PercentagePricing extends PricingStrategy {
  /** @param {number} percent integer 0..100 */
  constructor(percent) {
    super();
    if (!Number.isInteger(percent) || percent < 0 || percent > 100) {
      throw new RangeError(`percent must be an integer 0..100, got ${percent}`);
    }
    this.percent = percent;
  }

  /** @inheritdoc */
  compute(unitPriceCents, quantity) {
    const base = unitPriceCents * quantity;
    // Integer "round half up": add half the divisor before dividing.
    // e.g. 333 * 85 = 28305 -> (28305 + 50) / 100 = 283.55 -> 283 cents.
    return Math.floor((base * (100 - this.percent) + 50) / 100);
  }
}

/** A fixed discount per unit once the quantity reaches a threshold. */
export class BulkPricing extends PricingStrategy {
  /**
   * @param {number} threshold minimum quantity (inclusive) for the discount
   * @param {number} discountCents discount per unit, non-negative integer
   */
  constructor(threshold, discountCents) {
    super();
    if (!Number.isInteger(threshold) || threshold < 1) {
      throw new RangeError(`threshold must be a positive integer, got ${threshold}`);
    }
    if (!Number.isInteger(discountCents) || discountCents < 0) {
      throw new RangeError(`discountCents must be a non-negative integer, got ${discountCents}`);
    }
    this.threshold = threshold;
    this.discountCents = discountCents;
  }

  /** @inheritdoc */
  compute(unitPriceCents, quantity) {
    if (quantity >= this.threshold) {
      // A discount larger than the unit price would make the price negative;
      // clamp the unit price at zero instead.
      return Math.max(0, unitPriceCents - this.discountCents) * quantity;
    }
    return unitPriceCents * quantity;
  }
}

/**
 * Creates a strategy from its name and JSON-style params (as in the fixtures).
 * @param {"regular" | "percentage" | "bulk"} name
 * @param {{percent?: number, threshold?: number, discount_cents?: number}} [params]
 * @returns {PricingStrategy}
 * @throws {UnknownStrategyError}
 */
export function createPricingStrategy(name, params = {}) {
  switch (name) {
    case 'regular':
      return new RegularPricing();
    case 'percentage':
      return new PercentagePricing(params.percent);
    case 'bulk':
      return new BulkPricing(params.threshold, params.discount_cents);
    default:
      throw new UnknownStrategyError(name);
  }
}

/** The context: a checkout whose pricing rule can be swapped at run time. */
export class PriceCalculator {
  /** @param {PricingStrategy} [strategy] defaults to regular pricing */
  constructor(strategy = new RegularPricing()) {
    this.strategy = strategy;
  }

  /**
   * Swaps the active strategy.
   * @param {PricingStrategy} strategy
   */
  setStrategy(strategy) {
    this.strategy = strategy;
  }

  /**
   * Total for a basket of lines under the active strategy.
   * @param {Array<{unitPriceCents: number, quantity: number}>} lines
   * @returns {number} cents
   */
  total(lines) {
    return lines.reduce((sum, line) => sum + this.strategy.price(line.unitPriceCents, line.quantity), 0);
  }
}

/**
 * @param {unknown} unitPriceCents
 * @param {unknown} quantity
 */
function validateLine(unitPriceCents, quantity) {
  if (!Number.isInteger(unitPriceCents) || unitPriceCents < 0) {
    throw new RangeError(`unitPriceCents must be a non-negative integer, got ${unitPriceCents}`);
  }
  if (!Number.isInteger(quantity) || quantity < 0) {
    throw new RangeError(`quantity must be a non-negative integer, got ${quantity}`);
  }
}

/**
 * Runnable demo: prices the same cart with each strategy by swapping the
 * calculator's strategy at run time, shows the bulk threshold and the
 * half-up rounding of the percentage strategy, and prints the errors for an
 * unknown strategy name and a negative quantity.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/strategy/pricing-strategy.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Strategy: pricing a cart ==');
  const cart = [
    { unitPriceCents: 1000, quantity: 2 },
    { unitPriceCents: 250, quantity: 12 },
  ];
  console.log(`cart -> 2 x 1000 + 12 x 250 cents`);
  const calculator = new PriceCalculator();
  console.log(`default (regular) total -> ${calculator.total(cart)} cents`);
  // Same calculator, different algorithm: only the strategy object changes.
  const choices = [
    ['percentage', { percent: 15 }],
    ['bulk', { threshold: 10, discount_cents: 50 }],
  ];
  for (const [name, params] of choices) {
    calculator.setStrategy(createPricingStrategy(name, params));
    console.log(`setStrategy(${name} ${JSON.stringify(params)}) total -> ${calculator.total(cart)} cents`);
  }
  // 333 * 0.85 = 283.05, and integer half-up rounding gives 283.
  console.log(`percentage 15 on 1 x 333 -> ${new PercentagePricing(15).price(333, 1)} cents`);
  // A discount bigger than the unit price clamps at zero instead of going negative.
  console.log(`bulk(1, 500) on 3 x 200 -> ${new BulkPricing(1, 500).price(200, 3)} cents`);
  console.log(`regular on an empty cart -> ${new PriceCalculator().total([])} cents`);
  try {
    createPricingStrategy('free');
  } catch (err) {
    console.log(`createPricingStrategy('free') -> error: ${err.name}: ${err.message}`);
  }
  try {
    new RegularPricing().price(100, -1);
  } catch (err) {
    console.log(`regular.price(100, -1) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
