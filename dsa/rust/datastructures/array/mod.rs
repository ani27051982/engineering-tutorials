//! # Dynamic array
//!
//! A growable array, the idea behind Rust's own `Vec<T>`, built by hand so
//! that the growth policy is visible.
//!
//! The array owns a fixed-size buffer of `capacity` slots and remembers how
//! many of them are in use (`len`). When a push finds the buffer full it
//! allocates a buffer twice as large and moves every element across. Doubling
//! (rather than growing by a constant) is what makes `push` **amortised O(1)**:
//! a resize that copies `n` elements only happens after `n/2` cheap pushes.
//!
//! | Operation | Time |
//! |---|---|
//! | `push` | O(1) amortised, O(n) on the push that resizes |
//! | `get` / `set` | O(1) |
//! | `insert` / `remove` at index `i` | O(n - i) (elements after `i` shift) |
//! | `index_of` | O(n) |
//!
//! Space is O(capacity). Once the array has grown past its initial 4 slots,
//! capacity is below twice the largest `len` so far; it never shrinks, so
//! removing elements does not bring it down.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// Number of slots a new array starts with. The shared fixtures depend on it.
pub const INITIAL_CAPACITY: usize = 4;

/// A growable, index-addressable sequence with an explicit doubling policy.
///
/// Invariants (true after every public method returns):
/// * `buffer.len()` is the capacity, at least [`INITIAL_CAPACITY`].
/// * Slots `0..len` are `Some` and slots `len..capacity` are `None`.
///
/// The buffer stores `Option<T>` so that unused slots need no value of `T`
/// and moving an element out is a safe `Option::take`, with no `unsafe`.
///
/// ```
/// use dsa::datastructures::array::DynamicArray;
///
/// let mut a = DynamicArray::new();
/// for x in [10, 20, 30] {
///     a.push(x);
/// }
/// a.insert(1, 15).unwrap();
/// assert_eq!(a.to_vec(), vec![10, 15, 20, 30]);
/// assert_eq!(a.remove(0), Ok(10));
/// assert_eq!(a.index_of(&30), Some(2));
/// assert!(a.get(99).is_err());
/// ```
#[derive(Debug, Clone)]
pub struct DynamicArray<T> {
    buffer: Box<[Option<T>]>,
    len: usize,
}

impl<T> Default for DynamicArray<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> DynamicArray<T> {
    /// Creates an empty array with [`INITIAL_CAPACITY`] slots. O(1).
    pub fn new() -> Self {
        Self {
            buffer: Self::empty_buffer(INITIAL_CAPACITY),
            len: 0,
        }
    }

    /// Number of elements stored. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.len
    }

    /// `true` when the array holds no elements. O(1).
    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// Number of slots allocated. Starts at 4, doubles, never shrinks. O(1).
    pub fn capacity(&self) -> usize {
        self.buffer.len()
    }

    /// Appends `value` at the end, doubling the capacity first if full.
    /// O(1) amortised.
    pub fn push(&mut self, value: T) {
        self.grow_if_full();
        self.buffer[self.len] = Some(value);
        self.len += 1;
    }

    /// Returns a reference to the element at `index`. O(1).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn get(&self, index: usize) -> Result<&T, DsaError> {
        self.check_index(index)?;
        // The invariant says slots below `len` are Some, so this always matches.
        self.buffer[index]
            .as_ref()
            .ok_or(DsaError::IndexOutOfBounds {
                index,
                len: self.len,
            })
    }

    /// Replaces the element at `index` with `value`. O(1).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn set(&mut self, index: usize, value: T) -> Result<(), DsaError> {
        self.check_index(index)?;
        self.buffer[index] = Some(value);
        Ok(())
    }

    /// Inserts `value` so that it ends up at `index`, shifting later
    /// elements one slot to the right. `index == len` appends. O(n - index).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index <= len`. The array is
    /// left unchanged (no growth happens) when the index is rejected.
    pub fn insert(&mut self, index: usize, value: T) -> Result<(), DsaError> {
        // Validate before growing so that a bad call has no side effect.
        if index > self.len {
            return Err(DsaError::IndexOutOfBounds {
                index,
                len: self.len,
            });
        }
        self.grow_if_full();
        // Walk from the back so that no element is overwritten before it moves.
        for slot in (index..self.len).rev() {
            self.buffer[slot + 1] = self.buffer[slot].take();
        }
        self.buffer[index] = Some(value);
        self.len += 1;
        Ok(())
    }

    /// Removes and returns the element at `index`, shifting later elements
    /// one slot to the left. Capacity is unchanged. O(n - index).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn remove(&mut self, index: usize) -> Result<T, DsaError> {
        self.check_index(index)?;
        let removed = self.buffer[index].take();
        for slot in index + 1..self.len {
            self.buffer[slot - 1] = self.buffer[slot].take();
        }
        self.len -= 1;
        removed.ok_or(DsaError::IndexOutOfBounds {
            index,
            len: self.len,
        })
    }

    /// Iterates over the elements in index order without copying them.
    pub fn iter(&self) -> impl Iterator<Item = &T> {
        // Slots below `len` are all Some, so flatten skips nothing.
        self.buffer[..self.len].iter().flatten()
    }

    /// Doubles the buffer when every slot is used. Moving each element is
    /// O(n), but it happens rarely enough to average out to O(1) per push.
    fn grow_if_full(&mut self) {
        if self.len < self.buffer.len() {
            return;
        }
        let mut bigger = Self::empty_buffer(self.buffer.len() * 2);
        for (new_slot, old_slot) in bigger.iter_mut().zip(self.buffer.iter_mut()) {
            *new_slot = old_slot.take();
        }
        self.buffer = bigger;
    }

    fn check_index(&self, index: usize) -> Result<(), DsaError> {
        if index < self.len {
            Ok(())
        } else {
            Err(DsaError::IndexOutOfBounds {
                index,
                len: self.len,
            })
        }
    }

    fn empty_buffer(capacity: usize) -> Box<[Option<T>]> {
        (0..capacity).map(|_| None).collect()
    }
}

impl<T: PartialEq> DynamicArray<T> {
    /// Index of the first element equal to `value`, or `None`. O(n).
    /// (The fixtures encode `None` as `-1`.)
    pub fn index_of(&self, value: &T) -> Option<usize> {
        self.iter().position(|item| item == value)
    }
}

impl<T: Clone> DynamicArray<T> {
    /// Copies the elements into a new `Vec` in index order. O(n).
    /// (Called `to_list` in the fixtures.)
    pub fn to_vec(&self) -> Vec<T> {
        self.iter().cloned().collect()
    }
}

impl<T> FromIterator<T> for DynamicArray<T> {
    /// Builds an array by pushing every item, so the usual growth policy applies.
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        let mut array = Self::new();
        for item in iter {
            array.push(item);
        }
        array
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_array_is_empty_with_capacity_four() {
        let a: DynamicArray<i32> = DynamicArray::new();
        assert!(a.is_empty());
        assert_eq!(a.len(), 0);
        assert_eq!(a.capacity(), 4);
        assert_eq!(a.to_vec(), Vec::<i32>::new());
    }

    #[test]
    fn capacity_doubles_only_when_full() {
        let mut a = DynamicArray::new();
        let mut seen = Vec::new();
        for i in 0..17 {
            a.push(i);
            seen.push(a.capacity());
        }
        assert_eq!(&seen[..4], &[4, 4, 4, 4]);
        assert_eq!(seen[4], 8);
        assert_eq!(seen[8], 16);
        assert_eq!(seen[16], 32);
        assert_eq!(a.to_vec(), (0..17).collect::<Vec<_>>());
    }

    #[test]
    fn get_and_set_check_bounds() {
        let mut a: DynamicArray<i32> = [1, 2, 3].into_iter().collect();
        assert_eq!(a.get(2), Ok(&3));
        assert_eq!(
            a.get(3),
            Err(DsaError::IndexOutOfBounds { index: 3, len: 3 })
        );
        a.set(0, 9).unwrap();
        assert_eq!(a.get(0), Ok(&9));
        assert!(a.set(3, 0).is_err());
    }

    #[test]
    fn insert_at_front_middle_and_end() {
        let mut a: DynamicArray<i32> = [2, 4].into_iter().collect();
        a.insert(0, 1).unwrap();
        a.insert(2, 3).unwrap();
        a.insert(4, 5).unwrap();
        assert_eq!(a.to_vec(), vec![1, 2, 3, 4, 5]);
        assert_eq!(a.capacity(), 8);
    }

    #[test]
    fn rejected_insert_does_not_grow() {
        let mut a: DynamicArray<i32> = [1, 2, 3, 4].into_iter().collect();
        assert!(a.insert(9, 0).is_err());
        assert_eq!(a.capacity(), 4, "a failed insert must have no side effect");
    }

    #[test]
    fn remove_shifts_left_and_never_shrinks() {
        let mut a: DynamicArray<i32> = (0..5).collect();
        assert_eq!(a.capacity(), 8);
        assert_eq!(a.remove(1), Ok(1));
        assert_eq!(a.remove(3), Ok(4));
        assert_eq!(a.to_vec(), vec![0, 2, 3]);
        while !a.is_empty() {
            a.remove(0).unwrap();
        }
        assert_eq!(a.capacity(), 8);
        assert!(a.remove(0).is_err());
    }

    #[test]
    fn index_of_finds_first_match() {
        let a: DynamicArray<&str> = ["a", "b", "a"].into_iter().collect();
        assert_eq!(a.index_of(&"a"), Some(0));
        assert_eq!(a.index_of(&"b"), Some(1));
        assert_eq!(a.index_of(&"z"), None);
    }

    #[test]
    fn works_with_non_copy_types() {
        let mut a = DynamicArray::new();
        a.push(String::from("x"));
        a.push(String::from("y"));
        assert_eq!(a.remove(0).unwrap(), "x");
        assert_eq!(a.iter().collect::<Vec<_>>(), vec!["y"]);
    }
}
