//! # Bit manipulation
//!
//! Answer questions about integers with bitwise operators instead of
//! arithmetic or loops over digits. The two workhorses:
//!
//! * `n & (n - 1)` clears the lowest set bit (count bits, test for a power
//!   of two);
//! * `x ^ x = 0`, `x ^ 0 = x` (cancel pairs).
//!
//! Inputs stay within the 32-bit range where the course needs every
//! language to agree (R's bit functions are 32-bit).
//!
//! | Module | Function | Time |
//! |---|---|---|
//! | [`countsetbits`] | `count_set_bits` | O(set bits) |
//! | [`poweroftwo`] | `is_power_of_two` | O(1) |
//! | [`singlenumber`] | `single_number` | O(n) |
//! | [`bitmasksubsets`] | `bitmask_subsets` | O(n · 2ⁿ) |
//!
//! Author: Animesh Kumar Dubey

pub mod bitmasksubsets;
pub mod countsetbits;
pub mod poweroftwo;
pub mod singlenumber;
