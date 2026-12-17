//! # Binary heaps: min-heap, max-heap and a stable priority queue
//!
//! A **binary heap** is a complete binary tree stored in a plain array, with
//! one ordering rule (the **heap property**): every parent comes *before*
//! its children. In a min-heap "before" means "smaller or equal", so the
//! root (index 0) is the minimum; in a max-heap it is the maximum.
//!
//! The array layout needs no pointers: the children of index `i` are
//! `2i + 1` and `2i + 2`, and its parent is `(i − 1) / 2`.
//!
//! * `push` appends at the end and **sifts up**: swap with the parent while
//!   the new value comes before it. O(log n).
//! * `pop` swaps the root with the last element, removes it, and **sifts
//!   down** the new root: swap with the child that comes first (the
//!   *smaller* child in a min-heap) while that child comes before it.
//!   O(log n). Swapping with the other child would break the property.
//! * `heapify` builds a heap from any list in O(n) by sifting down every
//!   internal node, from index `n/2 − 1` back to 0. (Most nodes are near the
//!   bottom and sift down only a level or two, which is why the total is
//!   linear, not O(n log n).)
//!
//! | Operation | Time |
//! |---|---|
//! | `push`, `pop` | O(log n) |
//! | `peek`, `len`, `is_empty` | O(1) |
//! | `heapify` | O(n) |
//! | `drain` | O(n log n) |
//!
//! [`MinHeap`] and [`MaxHeap`] share one implementation that is
//! parameterised by the "comes before" test. The [`priorityqueue`] variant
//! reuses it to order `(priority, insertion number)` pairs, which makes
//! equal priorities come out first in, first out.
//!
//! `std::collections::BinaryHeap` is the standard max-heap; wrap values in
//! `std::cmp::Reverse` to get a min-heap.
//!
//! Author: Animesh Kumar Dubey

pub mod priorityqueue;

use crate::DsaError;

/// The array-backed heap shared by every type in this module.
///
/// `before(a, b)` is `true` when `a` must be nearer the root than `b`.
/// Invariant: `before(child, parent)` is `false` for every child, so the
/// root is an element that nothing comes before.
#[derive(Debug, Clone)]
pub(crate) struct Heap<T> {
    items: Vec<T>,
    before: fn(&T, &T) -> bool,
}

impl<T> Heap<T> {
    pub(crate) fn new(before: fn(&T, &T) -> bool) -> Self {
        Self {
            items: Vec::new(),
            before,
        }
    }

    pub(crate) fn len(&self) -> usize {
        self.items.len()
    }

    pub(crate) fn push(&mut self, value: T) {
        self.items.push(value);
        self.sift_up(self.items.len() - 1);
    }

    pub(crate) fn pop(&mut self) -> Result<T, DsaError> {
        if self.items.is_empty() {
            return Err(DsaError::Empty);
        }
        // Move the root to the end, where `Vec::pop` takes it in O(1).
        let last = self.items.len() - 1;
        self.items.swap(0, last);
        let top = self.items.pop().ok_or(DsaError::Empty)?;
        // With one element there is nothing left to sift (and index 0 would
        // not exist); `sift_down` handles that by its bounds checks.
        self.sift_down(0);
        Ok(top)
    }

    pub(crate) fn peek(&self) -> Result<&T, DsaError> {
        self.items.first().ok_or(DsaError::Empty)
    }

    pub(crate) fn heapify(&mut self, items: Vec<T>) {
        self.items = items;
        for i in (0..self.items.len() / 2).rev() {
            self.sift_down(i);
        }
    }

    pub(crate) fn drain(&mut self) -> Vec<T> {
        let mut out = Vec::with_capacity(self.items.len());
        while let Ok(top) = self.pop() {
            out.push(top);
        }
        out
    }

    fn sift_up(&mut self, mut i: usize) {
        while i > 0 {
            let parent = (i - 1) / 2;
            if !(self.before)(&self.items[i], &self.items[parent]) {
                break;
            }
            self.items.swap(i, parent);
            i = parent;
        }
    }

    fn sift_down(&mut self, mut i: usize) {
        let n = self.items.len();
        loop {
            // Pick whichever of i, left, right comes first.
            let mut first = i;
            for child in [2 * i + 1, 2 * i + 2] {
                if child < n && (self.before)(&self.items[child], &self.items[first]) {
                    first = child;
                }
            }
            if first == i {
                break;
            }
            self.items.swap(i, first);
            i = first;
        }
    }
}

/// Generates the public wrapper type for one ordering, so that the min- and
/// max-heap have identical, fully documented APIs without duplicated code.
macro_rules! ordered_heap {
    ($(#[$doc:meta])* $name:ident, $before:expr, $word:literal) => {
        $(#[$doc])*
        #[derive(Debug, Clone)]
        pub struct $name<T> {
            heap: Heap<T>,
        }

        impl<T: Ord> Default for $name<T> {
            fn default() -> Self {
                Self::new()
            }
        }

        impl<T: Ord> $name<T> {
            /// Creates an empty heap. O(1).
            pub fn new() -> Self {
                Self { heap: Heap::new($before) }
            }

            /// Adds `value`, sifting it up. O(log n).
            pub fn push(&mut self, value: T) {
                self.heap.push(value);
            }

            #[doc = concat!("Removes and returns the ", $word, " value. O(log n).")]
            ///
            /// # Errors
            /// [`DsaError::Empty`] when the heap is empty.
            pub fn pop(&mut self) -> Result<T, DsaError> {
                self.heap.pop()
            }

            #[doc = concat!("The ", $word, " value, without removing it. O(1).")]
            ///
            /// # Errors
            /// [`DsaError::Empty`] when the heap is empty.
            pub fn peek(&self) -> Result<&T, DsaError> {
                self.heap.peek()
            }

            /// Replaces the contents with `items`, built bottom-up in O(n).
            pub fn heapify(&mut self, items: Vec<T>) {
                self.heap.heapify(items);
            }

            /// Pops everything, returning the values in pop order; the heap
            /// is empty afterwards. O(n log n). This is heap sort.
            pub fn drain(&mut self) -> Vec<T> {
                self.heap.drain()
            }

            /// Number of values. O(1). (Called `size` in the fixtures.)
            pub fn len(&self) -> usize {
                self.heap.len()
            }

            /// `true` when the heap is empty. O(1).
            pub fn is_empty(&self) -> bool {
                self.heap.len() == 0
            }
        }

        impl<T: Ord> FromIterator<T> for $name<T> {
            /// Collects the items and heapifies them in O(n).
            fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
                let mut heap = Self::new();
                heap.heapify(iter.into_iter().collect());
                heap
            }
        }
    };
}

ordered_heap!(
    /// A binary min-heap: `pop` and `peek` give the smallest value.
    ///
    /// ```
    /// use dsa::datastructures::heap::MinHeap;
    ///
    /// let mut heap: MinHeap<i32> = [5, 3, 8, 1].into_iter().collect();
    /// heap.push(2);
    /// assert_eq!(heap.peek(), Ok(&1));
    /// assert_eq!(heap.drain(), vec![1, 2, 3, 5, 8]);
    /// ```
    MinHeap,
    |a: &T, b: &T| a < b,
    "smallest"
);

ordered_heap!(
    /// A binary max-heap: `pop` and `peek` give the largest value.
    ///
    /// ```
    /// use dsa::datastructures::heap::MaxHeap;
    ///
    /// let mut heap: MaxHeap<i32> = [5, 3, 8, 1].into_iter().collect();
    /// assert_eq!(heap.pop(), Ok(8));
    /// assert_eq!(heap.drain(), vec![5, 3, 1]);
    /// ```
    MaxHeap,
    |a: &T, b: &T| a > b,
    "largest"
);

#[cfg(test)]
mod tests {
    use super::*;

    /// The heap property, checked on the raw array.
    fn is_heap<T>(heap: &Heap<T>) -> bool {
        (1..heap.items.len()).all(|i| !(heap.before)(&heap.items[i], &heap.items[(i - 1) / 2]))
    }

    #[test]
    fn empty_heaps_error() {
        let mut min: MinHeap<i32> = MinHeap::new();
        assert_eq!(min.pop(), Err(DsaError::Empty));
        assert_eq!(min.peek(), Err(DsaError::Empty));
        assert!(min.drain().is_empty());
        let mut max: MaxHeap<i32> = MaxHeap::default();
        assert_eq!(max.pop(), Err(DsaError::Empty));
        assert!(max.is_empty());
    }

    #[test]
    fn pop_last_element_leaves_an_empty_heap() {
        let mut heap = MinHeap::new();
        heap.push(4);
        assert_eq!(heap.pop(), Ok(4));
        assert_eq!(heap.peek(), Err(DsaError::Empty));
        heap.push(6);
        assert_eq!(heap.peek(), Ok(&6));
    }

    #[test]
    fn min_heap_pops_ascending_with_duplicates() {
        let mut heap = MinHeap::new();
        for x in [5, -1, 3, 3, 0, 9, -1] {
            heap.push(x);
            assert!(is_heap(&heap.heap));
        }
        assert_eq!(heap.len(), 7);
        assert_eq!(heap.drain(), vec![-1, -1, 0, 3, 3, 5, 9]);
    }

    #[test]
    fn sift_down_picks_the_child_that_comes_first() {
        // After popping 1, the root 9 must swap with 2 (the smaller child),
        // not with 5, or 5 would sit above 2.
        let mut heap: MinHeap<i32> = MinHeap::new();
        heap.heapify(vec![1, 5, 2, 9]);
        assert_eq!(heap.pop(), Ok(1));
        assert!(is_heap(&heap.heap));
        assert_eq!(heap.pop(), Ok(2));
        let mut heap: MaxHeap<i32> = MaxHeap::new();
        heap.heapify(vec![9, 2, 5, 1]);
        assert_eq!(heap.pop(), Ok(9));
        assert_eq!(heap.pop(), Ok(5));
    }

    #[test]
    fn heapify_replaces_contents() {
        let mut heap = MaxHeap::new();
        heap.push(100);
        heap.heapify(vec![3, 1, 4, 1, 5, 9, 2, 6]);
        assert!(is_heap(&heap.heap));
        assert_eq!(heap.len(), 8);
        assert_eq!(heap.drain(), vec![9, 6, 5, 4, 3, 2, 1, 1]);
        heap.heapify(Vec::new());
        assert!(heap.is_empty());
    }
}
