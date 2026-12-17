//! # Hash tables: separate chaining and linear probing
//!
//! A hash table maps keys to values in O(1) expected time. A **hash
//! function** turns the key into a bucket index, so a lookup jumps straight
//! to the right place instead of searching. Two keys can land in the same
//! bucket (a **collision**); the two classic ways to cope are the two
//! variants in this folder:
//!
//! * [`chaining`]: every bucket holds a small list ("chain") of entries.
//! * [`linearprobing`]: one entry per slot; a collision tries the next slot,
//!   and the next, until it finds room ("open addressing").
//!
//! Both keep the table at most 3/4 full (the **load factor**). When a new
//! key would push it past that, the capacity doubles and every entry is
//! re-bucketed, so chains stay short and probe runs stay short: O(1)
//! expected per operation, O(n) for the one insert that resizes (amortised
//! O(1)).
//!
//! ## Rules shared by every language in this repository
//!
//! Keys are `i64`. The hash is the identity and the bucket is the key
//! **floored modulo** the capacity ([`bucket`]): `bucket(-1, 8) == 7`. A
//! real table would use a hash that scrambles the bits (Rust's `HashMap`
//! uses SipHash, which also resists collision attacks); the identity hash
//! makes collisions easy to predict and test: 1, 9, 17 and −7 all collide at
//! capacity 8. Initial capacity 8, load factor checked in integers as
//! `4 * (count + 1) > 3 * capacity`, never shrinking.
//!
//! Author: Animesh Kumar Dubey

pub mod chaining;
pub mod linearprobing;

/// Number of buckets (or slots) in a new table.
pub const INITIAL_CAPACITY: usize = 8;

/// The bucket of `key` in a table of `capacity` buckets: `key` floored
/// modulo `capacity`, always in `0..capacity`. O(1).
///
/// `%` in Rust (as in C, Java, Go and JavaScript) keeps the sign of the
/// left operand, so `-1 % 8 == -1`, which is not a valid index;
/// [`i64::rem_euclid`] is the floored version that Python's `%` gives.
///
/// ```
/// use dsa::datastructures::hashtable::bucket;
///
/// assert_eq!(bucket(9, 8), 1);
/// assert_eq!(bucket(-1, 8), 7);
/// assert_eq!(bucket(-7, 8), 1);
/// ```
///
/// # Panics
/// If `capacity` is 0 (a division by zero); the tables never call it so.
pub fn bucket(key: i64, capacity: usize) -> usize {
    // A capacity always fits in i64 on 64-bit targets, and the result is in
    // 0..capacity, so both casts are lossless.
    key.rem_euclid(capacity as i64) as usize
}

/// `true` when storing one more entry would push `occupied / capacity` past
/// the maximum load factor 3/4. Integers only, so there is no rounding.
fn exceeds_load_factor(occupied: usize, capacity: usize) -> bool {
    4 * (occupied + 1) > 3 * capacity
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bucket_is_floored_modulo() {
        assert_eq!(bucket(0, 8), 0);
        assert_eq!(bucket(17, 8), 1);
        assert_eq!(bucket(-1, 8), 7);
        assert_eq!(bucket(-8, 8), 0);
        assert_eq!(bucket(-9, 8), 7);
        assert_eq!(bucket(i64::MIN, 8), 0);
    }

    #[test]
    fn load_factor_threshold() {
        // capacity 8 holds 6 entries; the 7th forces a resize.
        assert!(!exceeds_load_factor(5, 8));
        assert!(exceeds_load_factor(6, 8));
    }
}
