//! Named regressions for the deque on a circular buffer.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::queue::deque::Deque;

#[test]
fn deque_push_front_wraps_below_zero() {
    // Bug: `(head - 1) % capacity` with truncating `%` gives -1 (in Rust a
    // usize underflow panic); the floored version wraps to the last slot.
    let mut d = Deque::new();
    d.push_front(1);
    d.push_front(0);
    d.push_back(2);
    assert_eq!(d.to_vec(), vec![0, 1, 2]);
    assert_eq!(d.capacity(), 4);
}

#[test]
fn deque_grow_while_wrapped_keeps_order() {
    // Bug: copying the raw buffer when growing puts the wrapped front part
    // after the back part.
    let mut d = Deque::new();
    d.push_back(3);
    d.push_front(2);
    d.push_front(1);
    d.push_back(4); // full, front is at the end of the buffer
    d.push_front(0); // grows
    assert_eq!(d.capacity(), 8);
    assert_eq!(d.to_vec(), vec![0, 1, 2, 3, 4]);
}

#[test]
fn deque_pop_back_index_uses_head_plus_size_minus_one() {
    // Bug: reading slot `len - 1` ignores `head`, which only works while
    // the deque has never wrapped.
    let mut d = Deque::new();
    for x in [1, 2, 3, 4] {
        d.push_back(x);
    }
    d.pop_front().unwrap();
    d.pop_front().unwrap();
    d.push_back(5); // wraps to slot 0
    assert_eq!(d.pop_back(), Ok(5));
    assert_eq!(d.pop_back(), Ok(4));
    assert_eq!(d.peek_back(), Ok(&3));
}
