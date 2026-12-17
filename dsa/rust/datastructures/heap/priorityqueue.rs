//! # Priority queue with FIFO tie-break
//!
//! A min-priority queue of `(priority, value)` pairs: `pop` returns the
//! entry with the smallest priority. A plain heap is **not stable**: two
//! entries with the same priority can come out in any order, because sifting
//! swaps elements across the array. Here each entry also gets a sequence
//! number from a per-queue counter, and entries are ordered by
//! `(priority, sequence)`, so among equal priorities the one pushed first
//! comes out first (FIFO). The counter is never reset, not even when the
//! queue becomes empty, so the order stays correct forever.
//!
//! | Operation | Time |
//! |---|---|
//! | `push`, `pop` | O(log n) |
//! | `peek`, `len`, `is_empty` | O(1) |
//! | `drain` | O(n log n) |
//!
//! Typical uses: Dijkstra's and Prim's algorithms, event simulation, task
//! schedulers where equal-priority tasks must run in arrival order.
//!
//! Author: Animesh Kumar Dubey

use super::Heap;
use crate::DsaError;

/// One queued entry; the derived field order is not used, see `before`.
#[derive(Debug, Clone)]
struct Entry<V> {
    priority: i64,
    sequence: u64,
    value: V,
}

/// `a` comes before `b` when it has a smaller priority, or the same
/// priority and an earlier sequence number. Never equal, so ties are gone.
fn before<V>(a: &Entry<V>, b: &Entry<V>) -> bool {
    (a.priority, a.sequence) < (b.priority, b.sequence)
}

/// A min-priority queue that is first in, first out among equal priorities.
///
/// ```
/// use dsa::datastructures::heap::priorityqueue::PriorityQueue;
///
/// let mut queue = PriorityQueue::new();
/// queue.push(2, "write tests");
/// queue.push(1, "fix the build");
/// queue.push(2, "write docs");
/// assert_eq!(queue.pop(), Ok((1, "fix the build")));
/// assert_eq!(queue.pop(), Ok((2, "write tests"))); // pushed before "write docs"
/// assert_eq!(queue.peek(), Ok((2, &"write docs")));
/// ```
#[derive(Debug, Clone)]
pub struct PriorityQueue<V> {
    heap: Heap<Entry<V>>,
    next_sequence: u64,
}

impl<V> Default for PriorityQueue<V> {
    fn default() -> Self {
        Self::new()
    }
}

impl<V> PriorityQueue<V> {
    /// Creates an empty queue. O(1).
    pub fn new() -> Self {
        Self {
            heap: Heap::new(before::<V>),
            next_sequence: 0,
        }
    }

    /// Queues `value` with `priority` (smaller comes out first). O(log n).
    pub fn push(&mut self, priority: i64, value: V) {
        let sequence = self.next_sequence;
        self.next_sequence += 1;
        self.heap.push(Entry {
            priority,
            sequence,
            value,
        });
    }

    /// Removes and returns the entry with the smallest priority; among equal
    /// priorities, the earliest pushed. O(log n).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the queue is empty.
    pub fn pop(&mut self) -> Result<(i64, V), DsaError> {
        self.heap.pop().map(|e| (e.priority, e.value))
    }

    /// The entry `pop` would return, without removing it. O(1).
    ///
    /// # Errors
    /// [`DsaError::Empty`] when the queue is empty.
    pub fn peek(&self) -> Result<(i64, &V), DsaError> {
        self.heap.peek().map(|e| (e.priority, &e.value))
    }

    /// Pops every entry, in pop order; the queue is empty afterwards.
    /// O(n log n).
    pub fn drain(&mut self) -> Vec<(i64, V)> {
        self.heap
            .drain()
            .into_iter()
            .map(|e| (e.priority, e.value))
            .collect()
    }

    /// Number of queued entries. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.heap.len()
    }

    /// `true` when nothing is queued. O(1).
    pub fn is_empty(&self) -> bool {
        self.heap.len() == 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_queue() {
        let mut queue: PriorityQueue<&str> = PriorityQueue::new();
        assert!(queue.is_empty());
        assert_eq!(queue.pop(), Err(DsaError::Empty));
        assert_eq!(queue.peek(), Err(DsaError::Empty));
        assert!(queue.drain().is_empty());
    }

    #[test]
    fn equal_priorities_are_fifo() {
        let mut queue = PriorityQueue::new();
        for i in 0..10 {
            queue.push(5, i);
        }
        let values: Vec<i32> = queue.drain().into_iter().map(|(_, v)| v).collect();
        assert_eq!(values, (0..10).collect::<Vec<_>>());
    }

    #[test]
    fn smaller_priority_first_then_fifo() {
        let mut queue = PriorityQueue::new();
        queue.push(3, 'a');
        queue.push(-1, 'b');
        queue.push(3, 'c');
        queue.push(0, 'd');
        queue.push(-1, 'e');
        assert_eq!(queue.len(), 5);
        assert_eq!(
            queue.drain(),
            vec![(-1, 'b'), (-1, 'e'), (0, 'd'), (3, 'a'), (3, 'c')]
        );
    }

    #[test]
    fn sequence_is_not_reset_when_empty() {
        let mut queue = PriorityQueue::new();
        queue.push(1, "old");
        queue.pop().unwrap();
        queue.push(1, "x");
        queue.push(1, "y");
        assert_eq!(queue.pop(), Ok((1, "x")));
        assert_eq!(queue.pop(), Ok((1, "y")));
    }
}
