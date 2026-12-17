//! Named regressions for the doubly and circular linked lists. Each test
//! name states the bug; the comment says how the buggy version fails.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::linkedlist::circular::CircularLinkedList;
use dsa::datastructures::linkedlist::doubly::DoublyLinkedList;

#[test]
fn doubly_pop_last_node_clears_both_head_and_tail() {
    // Bug: clearing only `head` leaves `tail` on the popped node, so the
    // backward walk still shows it and the next push_back links from it.
    let mut list = DoublyLinkedList::new();
    list.push_front(1);
    assert_eq!(list.pop_front(), Ok(1));
    assert!(list.to_vec_reverse().is_empty());
    list.push_back(2);
    assert_eq!(list.to_vec(), vec![2]);
    assert_eq!(list.to_vec_reverse(), vec![2]);
}

#[test]
fn doubly_insert_middle_fixes_both_back_links() {
    // Bug: forgetting `after.prev = node` keeps the forward walk right but
    // makes the backward walk skip the new node.
    let mut list: DoublyLinkedList<i32> = [1, 2, 4].into_iter().collect();
    list.insert(2, 3).unwrap();
    assert_eq!(list.to_vec(), vec![1, 2, 3, 4]);
    assert_eq!(list.to_vec_reverse(), vec![4, 3, 2, 1]);
}

#[test]
fn doubly_reverse_swaps_head_and_tail() {
    // Bug: swapping every node's links but not head/tail leaves `head` on
    // the old first node, which is now the last one.
    let mut list: DoublyLinkedList<i32> = (1..=3).collect();
    list.reverse();
    assert_eq!(list.peek_front(), Ok(&3));
    assert_eq!(list.peek_back(), Ok(&1));
    list.push_front(4);
    list.push_back(0);
    assert_eq!(list.to_vec(), vec![4, 3, 2, 1, 0]);
    assert_eq!(list.to_vec_reverse(), vec![0, 1, 2, 3, 4]);
}

#[test]
fn circular_remove_tail_moves_tail_back() {
    // Bug: unlinking the tail without moving `tail` to its predecessor
    // leaves peek_back and push_back on a detached node.
    let mut ring: CircularLinkedList<i32> = (1..=4).collect();
    assert!(ring.remove(&4));
    assert_eq!(ring.peek_back(), Ok(&3));
    ring.push_back(5);
    assert_eq!(ring.to_vec(), vec![1, 2, 3, 5]);
    assert_eq!(ring.cycle(6), vec![1, 2, 3, 5, 1, 2]);
}

#[test]
fn circular_single_node_points_to_itself() {
    // Bug: a lone node with no self-link breaks the walk round the ring;
    // popping it without clearing `tail` keeps a dangling tail.
    let mut ring = CircularLinkedList::new();
    ring.push_front(7);
    assert_eq!(ring.cycle(3), vec![7, 7, 7]);
    assert_eq!(ring.pop_front(), Ok(7));
    assert!(ring.is_empty());
    assert!(ring.peek_back().is_err());
    ring.push_back(8);
    assert_eq!(ring.cycle(2), vec![8, 8]);
}

#[test]
fn circular_rotate_uses_k_mod_size() {
    // Bug: stepping k times instead of k mod n is correct but O(k); a huge
    // k would hang. rotate(13) on 5 elements equals rotate(3).
    let mut a: CircularLinkedList<i32> = (1..=5).collect();
    let mut b = a.clone();
    a.rotate(13);
    b.rotate(3);
    assert_eq!(a.to_vec(), b.to_vec());
    a.rotate(usize::MAX); // 2^64 - 1 is a multiple of 5: finishes instantly
    assert_eq!(a.to_vec(), vec![4, 5, 1, 2, 3]);
}
