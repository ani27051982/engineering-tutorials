//! # Strategy
//!
//! A [`Checkout`] needs *a* pricing rule but should not care which one. Each
//! rule is a separate type implementing [`PricingStrategy`], and the checkout
//! holds a `Box<dyn PricingStrategy>` that can be swapped at run time.
//!
//! All money is integer cents (`u64`), never floats: `0.1 + 0.2 != 0.3` in
//! binary floating point, and a till must not lose cents.
//!
//! The three rules match `designpatterns/fixtures/regression/strategy.json`:
//!
//! | name | rule |
//! |---|---|
//! | `regular` | `unit * qty` |
//! | `percentage` | `(base * (100 - p) + 50) / 100`, i.e. round half up |
//! | `bulk` | `(unit - discount) * qty` when `qty >= threshold`, else `unit * qty` |
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// A pricing rule: turns a unit price and a quantity into a total.
pub trait PricingStrategy {
    /// Short name of the rule, e.g. `"bulk"`.
    fn name(&self) -> &'static str;
    /// Total in cents for `quantity` items at `unit_cents` each.
    ///
    /// # Panics
    /// If the total does not fit in a `u64` (see [`line_total`]).
    fn price_cents(&self, unit_cents: u64, quantity: u64) -> u64;
}

/// `unit_cents * quantity`, stopping when the result does not fit.
///
/// A plain `*` panics on overflow only in debug builds; a release build wraps
/// around and would charge a wrong, much smaller amount.
///
/// # Panics
/// If the product does not fit in a `u64`.
pub fn line_total(unit_cents: u64, quantity: u64) -> u64 {
    unit_cents
        .checked_mul(quantity)
        .expect("total does not fit in u64 cents")
}

/// Full price, no discount.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct RegularPricing;

impl PricingStrategy for RegularPricing {
    fn name(&self) -> &'static str {
        "regular"
    }

    fn price_cents(&self, unit_cents: u64, quantity: u64) -> u64 {
        line_total(unit_cents, quantity)
    }
}

/// A percentage off the whole order, rounded half up to the nearest cent.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PercentageDiscount {
    percent: u64,
}

impl PercentageDiscount {
    /// `percent` off (0 to 100 inclusive).
    ///
    /// # Errors
    /// [`StrategyError::InvalidParam`] if `percent > 100`.
    pub fn new(percent: u64) -> Result<Self, StrategyError> {
        if percent > 100 {
            return Err(StrategyError::InvalidParam("percent".into(), percent));
        }
        Ok(PercentageDiscount { percent })
    }
}

impl PricingStrategy for PercentageDiscount {
    fn name(&self) -> &'static str {
        "percentage"
    }

    fn price_cents(&self, unit_cents: u64, quantity: u64) -> u64 {
        // u128, so that the factor of up to 100 cannot overflow.
        let base = u128::from(line_total(unit_cents, quantity));
        // Adding 50 before the integer division turns truncation into
        // "round half up": 28305 / 100 -> 283, 28350 / 100 -> 284.
        // The result is never above `base`, so it fits in a u64 again.
        ((base * u128::from(100 - self.percent) + 50) / 100) as u64
    }
}

/// A fixed discount per unit once the quantity reaches a threshold.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BulkDiscount {
    threshold: u64,
    discount_cents: u64,
}

impl BulkDiscount {
    /// `discount_cents` off each unit when buying at least `threshold` units.
    pub fn new(threshold: u64, discount_cents: u64) -> Self {
        BulkDiscount {
            threshold,
            discount_cents,
        }
    }
}

impl PricingStrategy for BulkDiscount {
    fn name(&self) -> &'static str {
        "bulk"
    }

    fn price_cents(&self, unit_cents: u64, quantity: u64) -> u64 {
        if quantity >= self.threshold {
            // saturating_sub: a discount bigger than the price makes the item
            // free, not a negative price (which u64 could not hold anyway).
            line_total(unit_cents.saturating_sub(self.discount_cents), quantity)
        } else {
            line_total(unit_cents, quantity)
        }
    }
}

/// Problems creating a strategy from configuration.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StrategyError {
    /// No strategy has this name.
    UnknownStrategy(String),
    /// A required parameter is missing.
    MissingParam(String),
    /// A parameter is out of range (name, value).
    InvalidParam(String, u64),
}

impl fmt::Display for StrategyError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            StrategyError::UnknownStrategy(n) => write!(f, "unknown pricing strategy {n}"),
            StrategyError::MissingParam(p) => write!(f, "missing parameter {p}"),
            StrategyError::InvalidParam(p, v) => write!(f, "invalid value {v} for {p}"),
        }
    }
}

impl std::error::Error for StrategyError {}

/// Builds a strategy from its name and parameters, as they would arrive from
/// a config file (the same shape as the fixture's `strategy` and `params`).
///
/// # Errors
/// [`StrategyError`] for an unknown name or a missing/invalid parameter.
pub fn strategy_from_config(
    name: &str,
    params: &BTreeMap<String, u64>,
) -> Result<Box<dyn PricingStrategy>, StrategyError> {
    let param = |key: &str| {
        params
            .get(key)
            .copied()
            .ok_or_else(|| StrategyError::MissingParam(key.to_string()))
    };
    match name {
        "regular" => Ok(Box::new(RegularPricing)),
        "percentage" => Ok(Box::new(PercentageDiscount::new(param("percent")?)?)),
        "bulk" => match (param("threshold")?, param("discount_cents")?) {
            (0, _) => Err(StrategyError::InvalidParam("threshold".into(), 0)),
            (threshold, discount) => Ok(Box::new(BulkDiscount::new(threshold, discount))),
        },
        other => Err(StrategyError::UnknownStrategy(other.to_string())),
    }
}

/// The context object: prices orders with whatever strategy it currently holds.
///
/// ```
/// use designpatterns::behavioral::strategy::*;
/// let mut checkout = Checkout::new(Box::new(RegularPricing));
/// assert_eq!(checkout.total(1999, 3), 5997);
/// checkout.set_strategy(Box::new(PercentageDiscount::new(10).unwrap()));
/// assert_eq!(checkout.total(1999, 3), 5397);
/// ```
pub struct Checkout {
    strategy: Box<dyn PricingStrategy>,
}

impl fmt::Debug for Checkout {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Checkout")
            .field("strategy", &self.strategy.name())
            .finish()
    }
}

impl Checkout {
    /// A checkout using `strategy`.
    pub fn new(strategy: Box<dyn PricingStrategy>) -> Self {
        Checkout { strategy }
    }

    /// Swaps the pricing rule; nothing else about the checkout changes.
    pub fn set_strategy(&mut self, strategy: Box<dyn PricingStrategy>) {
        self.strategy = strategy;
    }

    /// Name of the current rule.
    pub fn strategy_name(&self) -> &'static str {
        self.strategy.name()
    }

    /// Total in cents using the current rule.
    pub fn total(&self, unit_cents: u64, quantity: u64) -> u64 {
        self.strategy.price_cents(unit_cents, quantity)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn params(pairs: &[(&str, u64)]) -> BTreeMap<String, u64> {
        pairs.iter().map(|(k, v)| (k.to_string(), *v)).collect()
    }

    #[test]
    fn regular_is_unit_times_quantity() {
        assert_eq!(RegularPricing.price_cents(250, 4), 1000);
        assert_eq!(RegularPricing.price_cents(0, 5), 0);
    }

    #[test]
    fn percentage_rounds_half_up() {
        let fifteen = PercentageDiscount::new(15).unwrap();
        assert_eq!(fifteen.price_cents(333, 1), 283); // 283.05 -> 283
        let half = PercentageDiscount::new(50).unwrap();
        assert_eq!(half.price_cents(1, 1), 1); // 0.5 -> 1 (half up)
        assert_eq!(PercentageDiscount::new(100).unwrap().price_cents(999, 2), 0);
        assert!(PercentageDiscount::new(101).is_err());
    }

    #[test]
    fn bulk_applies_at_threshold_only() {
        let bulk = BulkDiscount::new(10, 100);
        assert_eq!(bulk.price_cents(1000, 9), 9000);
        assert_eq!(bulk.price_cents(1000, 10), 9000);
        assert_eq!(BulkDiscount::new(1, 500).price_cents(300, 2), 0);
    }

    #[test]
    #[should_panic(expected = "total does not fit in u64 cents")]
    fn a_total_that_does_not_fit_stops_instead_of_wrapping_to_a_wrong_price() {
        // Exactly 2^64: a wrapping multiplication would sell both for 0 cents.
        RegularPricing.price_cents(u64::MAX / 2 + 1, 2);
    }

    #[test]
    fn a_percentage_of_the_largest_total_is_exact() {
        let ten = PercentageDiscount::new(10).unwrap();
        assert_eq!(ten.price_cents(u64::MAX, 1), 16_602_069_666_338_596_454);
    }

    #[test]
    fn from_config_builds_each_strategy() {
        let s = strategy_from_config("bulk", &params(&[("threshold", 2), ("discount_cents", 5)]))
            .unwrap();
        assert_eq!((s.name(), s.price_cents(10, 2)), ("bulk", 10));
        let s = strategy_from_config("percentage", &params(&[("percent", 10)])).unwrap();
        assert_eq!(s.price_cents(1000, 1), 900);
        assert_eq!(
            strategy_from_config("regular", &params(&[]))
                .unwrap()
                .name(),
            "regular"
        );
    }

    #[test]
    fn from_config_errors() {
        assert_eq!(
            strategy_from_config("vip", &params(&[])).err(),
            Some(StrategyError::UnknownStrategy("vip".into()))
        );
        assert_eq!(
            strategy_from_config("bulk", &params(&[("threshold", 2)])).err(),
            Some(StrategyError::MissingParam("discount_cents".into()))
        );
        assert_eq!(
            strategy_from_config("percentage", &params(&[("percent", 200)])).err(),
            Some(StrategyError::InvalidParam("percent".into(), 200))
        );
        let zero = params(&[("threshold", 0), ("discount_cents", 5)]);
        assert_eq!(
            strategy_from_config("bulk", &zero).err(),
            Some(StrategyError::InvalidParam("threshold".into(), 0))
        );
    }

    #[test]
    fn checkout_swaps_strategy_at_run_time() {
        let mut checkout = Checkout::new(Box::new(RegularPricing));
        assert_eq!(checkout.strategy_name(), "regular");
        checkout.set_strategy(Box::new(BulkDiscount::new(3, 10)));
        assert_eq!(checkout.strategy_name(), "bulk");
        assert_eq!(checkout.total(100, 3), 270);
    }
}
