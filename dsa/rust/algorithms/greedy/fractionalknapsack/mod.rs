//! # Fractional knapsack
//!
//! Like the 0/1 knapsack, but any fraction of an item may be taken. Then the
//! greedy rule "best value per unit of weight first" is optimal:
//! O(n log n) for the sort.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;
use std::fmt;

/// Why [`fractional_knapsack`] rejected its input.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FractionalKnapsackError {
    /// `weights` and `values` have different lengths.
    LengthMismatch {
        /// `weights.len()`.
        weights: usize,
        /// `values.len()`.
        values: usize,
    },
    /// The capacity is negative.
    NegativeCapacity(i64),
    /// An item weighs zero or less (its value per unit would be undefined).
    NonPositiveWeight {
        /// The item's index.
        index: usize,
        /// Its weight.
        weight: i64,
    },
    /// An item has a negative value.
    NegativeValue {
        /// The item's index.
        index: usize,
        /// Its value.
        value: i64,
    },
}

impl fmt::Display for FractionalKnapsackError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::LengthMismatch { weights, values } => {
                write!(f, "{weights} weights but {values} values")
            }
            Self::NegativeCapacity(c) => write!(f, "capacity {c} is negative"),
            Self::NonPositiveWeight { index, weight } => {
                write!(f, "item {index} has non-positive weight {weight}")
            }
            Self::NegativeValue { index, value } => {
                write!(f, "item {index} has negative value {value}")
            }
        }
    }
}

impl std::error::Error for FractionalKnapsackError {}

/// The largest total value that fits in `capacity` when any fraction of an
/// item may be taken (item `i` has weight `weights[i]`, value `values[i]`).
///
/// 1. Order items by value per unit of weight, `values[i] / weights[i]`,
///    highest first (ties: lower index first; the total does not depend on
///    it). Ratios are compared by **cross-multiplication**,
///    `v_i · w_j` vs `v_j · w_i` in `i128`, so no float rounding can
///    misorder two items.
/// 2. Walk the items: take `min(weight, room)` of each, worth
///    `value · take / weight` (in `f64`: `1 / 3` of an item must give
///    `3.333…`, not the integer 3), until the knapsack is full.
///
/// **Why greedy works here and not for 0/1:** a unit of weight is a unit of
/// weight; filling it with the best ratio available can never be beaten.
/// With indivisible items the last item may not fit and the argument fails.
///
/// O(n log n) time, O(n) extra space.
///
/// # Errors
/// [`FractionalKnapsackError`] for mismatched lengths, a negative capacity,
/// a weight `<= 0` or a negative value (checked in that order).
///
/// ```
/// use dsa::algorithms::greedy::fractionalknapsack::fractional_knapsack;
/// let best = fractional_knapsack(&[10, 20, 30], &[60, 100, 120], 50).unwrap();
/// assert!((best - 240.0).abs() < 1e-9);
/// ```
pub fn fractional_knapsack(
    weights: &[i64],
    values: &[i64],
    capacity: i64,
) -> Result<f64, FractionalKnapsackError> {
    if weights.len() != values.len() {
        return Err(FractionalKnapsackError::LengthMismatch {
            weights: weights.len(),
            values: values.len(),
        });
    }
    if capacity < 0 {
        return Err(FractionalKnapsackError::NegativeCapacity(capacity));
    }
    if let Some((index, &weight)) = weights.iter().enumerate().find(|(_, &w)| w <= 0) {
        return Err(FractionalKnapsackError::NonPositiveWeight { index, weight });
    }
    if let Some((index, &value)) = values.iter().enumerate().find(|(_, &v)| v < 0) {
        return Err(FractionalKnapsackError::NegativeValue { index, value });
    }

    let mut order: Vec<usize> = (0..weights.len()).collect();
    // Stable sort: equal ratios keep their input (index) order.
    order.sort_by(|&i, &j| by_ratio_descending(weights, values, i, j));

    let mut room = capacity;
    let mut total = 0.0;
    for i in order {
        if room == 0 {
            break;
        }
        let take = weights[i].min(room);
        total += values[i] as f64 * take as f64 / weights[i] as f64;
        room -= take;
    }
    Ok(total)
}

/// Orders item `i` before item `j` when `values[i] / weights[i]` is larger,
/// using `v_i · w_j` vs `v_j · w_i` (weights are positive, so the inequality
/// keeps its direction). `i128` cannot overflow for `i64` inputs.
fn by_ratio_descending(weights: &[i64], values: &[i64], i: usize, j: usize) -> Ordering {
    let left = i128::from(values[i]) * i128::from(weights[j]);
    let right = i128::from(values[j]) * i128::from(weights[i]);
    right.cmp(&left)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(actual: f64, expected: f64) -> bool {
        (actual - expected).abs() <= 1e-6
    }

    #[test]
    fn classic_example() {
        let best = fractional_knapsack(&[10, 20, 30], &[60, 100, 120], 50).unwrap();
        assert!(close(best, 240.0));
    }

    #[test]
    fn fractions_are_not_truncated() {
        let best = fractional_knapsack(&[3], &[10], 1).unwrap();
        assert!(close(best, 10.0 / 3.0), "{best}");
    }

    #[test]
    fn sorts_by_ratio_not_value_or_weight() {
        let best = fractional_knapsack(&[4, 1, 3, 2], &[8, 7, 9, 1], 5).unwrap();
        assert!(close(best, 18.0), "{best}");
    }

    #[test]
    fn empty_zero_capacity_and_everything_fits() {
        assert_eq!(fractional_knapsack(&[], &[], 10), Ok(0.0));
        assert_eq!(fractional_knapsack(&[1, 2], &[10, 20], 0), Ok(0.0));
        assert!(close(
            fractional_knapsack(&[1, 2, 3], &[6, 10, 12], 100).unwrap(),
            28.0
        ));
    }

    #[test]
    fn zero_value_items_are_fine() {
        assert!(close(
            fractional_knapsack(&[3, 2], &[0, 5], 4).unwrap(),
            5.0
        ));
    }

    #[test]
    fn errors() {
        use FractionalKnapsackError::*;
        assert_eq!(
            fractional_knapsack(&[1, 2], &[1], 3),
            Err(LengthMismatch {
                weights: 2,
                values: 1
            })
        );
        assert_eq!(
            fractional_knapsack(&[1], &[1], -1),
            Err(NegativeCapacity(-1))
        );
        assert_eq!(
            fractional_knapsack(&[0, 2], &[5, 5], 3),
            Err(NonPositiveWeight {
                index: 0,
                weight: 0
            })
        );
        assert_eq!(
            fractional_knapsack(&[1], &[-1], 1),
            Err(NegativeValue {
                index: 0,
                value: -1
            })
        );
    }

    #[test]
    fn error_messages() {
        assert_eq!(
            FractionalKnapsackError::NegativeCapacity(-2).to_string(),
            "capacity -2 is negative"
        );
    }
}
