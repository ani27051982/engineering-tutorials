/**
 * Strategy pattern: interchangeable pricing rules behind one `price()` method.
 *
 * The checkout ({@link PriceCalculator}) does not know which rule is active;
 * it just asks the current strategy. New rules are new classes, not new
 * branches in a growing `switch`.
 *
 * Money is integer cents throughout. Floating-point cents (19.99 * 3) give
 * answers like 59.97000000000001, so never use them for money.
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
   */
  price(unitPriceCents, quantity) {
    validateLine(unitPriceCents, quantity);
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
