//! # Single number
//!
//! Every value appears twice except one: find it with XOR, in one pass and
//! O(1) extra space. `x ^ x = 0` and `x ^ 0 = x`, and XOR is commutative
//! and associative, so all the pairs cancel and the single value remains.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// The value that appears once in `nums` when every other value appears
/// exactly twice: the XOR of all values. Negative numbers work too (XOR
/// acts on their two's-complement bits).
///
/// The accumulator starts at **0**, the identity of XOR. Starting it at
/// `nums[0]` and then XOR-ing every element (including `nums[0]` again)
/// cancels the first element by mistake.
///
/// The precondition (pairs plus one single) is not checked; on other inputs
/// the result is simply the XOR of everything.
///
/// O(n) time, O(1) extra space. A hash set would also work, with O(n) space.
///
/// # Errors
/// [`DsaError::Empty`] if `nums` is empty (there is no single number).
///
/// ```
/// use dsa::algorithms::bitmanipulation::singlenumber::single_number;
/// assert_eq!(single_number(&[4, 1, 2, 1, 2]), Ok(4));
/// ```
pub fn single_number(nums: &[i64]) -> Result<i64, DsaError> {
    if nums.is_empty() {
        return Err(DsaError::Empty);
    }
    Ok(nums.iter().fold(0, |acc, &x| acc ^ x))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn examples() {
        assert_eq!(single_number(&[2, 2, 1]), Ok(1));
        assert_eq!(single_number(&[4, 1, 2, 1, 2]), Ok(4));
        assert_eq!(single_number(&[1]), Ok(1));
    }

    #[test]
    fn zero_and_negatives() {
        assert_eq!(single_number(&[0, 7, 7]), Ok(0));
        assert_eq!(single_number(&[-3, 5, 5]), Ok(-3));
        assert_eq!(single_number(&[i64::MIN, 9, 9]), Ok(i64::MIN));
    }

    #[test]
    fn single_value_first() {
        // Guards the "start the accumulator at nums[0]" bug.
        assert_eq!(single_number(&[6, 3, 3]), Ok(6));
    }

    #[test]
    fn empty_is_an_error() {
        assert_eq!(single_number(&[]), Err(DsaError::Empty));
    }
}
