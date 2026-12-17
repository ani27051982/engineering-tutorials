//! Named regressions for the data structures: one test per bug that is easy
//! to reintroduce. Each test name states the bug it guards against, and the
//! comment says how the buggy version would fail.
//!
//! Author: Animesh Kumar Dubey

use crate::support::with_small_stack;
use dsa::datastructures::array::DynamicArray;
use dsa::datastructures::binarysearchtree::BinarySearchTree;
use dsa::datastructures::linkedlist::LinkedList;
use dsa::datastructures::queue::Queue;

#[test]
fn queue_wrap_then_grow_keeps_fifo_order() {
    // Bug: growing by copying slots 0..cap verbatim, instead of unrolling
    // from `head`, puts the wrapped tail elements in front of the head ones.
    let mut queue = Queue::new();
    for x in [1, 2, 3] {
        queue.enqueue(x);
    }
    queue.dequeue().unwrap();
    queue.dequeue().unwrap();
    for x in 4..=8 {
        queue.enqueue(x); // wraps, then grows from 4 to 8 slots
    }
    let drained: Vec<i32> = std::iter::from_fn(|| queue.dequeue().ok()).collect();
    assert_eq!(drained, vec![3, 4, 5, 6, 7, 8]);
}

#[test]
fn bst_remove_root_with_two_children_uses_in_order_successor() {
    // Bug: replacing the root with the left child (or the predecessor)
    // changes the shape, so the pre-order no longer matches every language.
    let mut tree: BinarySearchTree<i32> = [50, 30, 70, 20, 40, 60, 80, 65].into_iter().collect();
    assert!(tree.remove(&50));
    assert_eq!(tree.preorder(), vec![60, 30, 20, 40, 70, 65, 80]);
    assert_eq!(tree.len(), 7);
    assert!(!tree.contains(&50));
}

#[test]
fn bst_with_10000_sorted_inserts_does_not_overflow_the_stack() {
    // Bug: recursive traversals and the derived recursive Drop go one stack
    // frame per level, and sorted inserts make the tree 10,000 levels deep.
    with_small_stack(|| {
        let tree: BinarySearchTree<u32> = (0..10_000).collect();
        assert_eq!(tree.height(), 10_000);
        assert_eq!(tree.inorder().len(), 10_000);
        assert_eq!(tree.preorder().len(), 10_000);
        drop(tree);
    });
}

#[test]
fn linked_list_pop_back_to_empty_clears_tail() {
    // Bug: leaving `tail` pointing at the freed node makes the next
    // push_back link from garbage, so the new element is lost.
    let mut list = LinkedList::new();
    list.push_back(1);
    list.push_back(2);
    list.pop_back().unwrap();
    list.pop_back().unwrap();
    list.push_back(3);
    assert_eq!(list.to_vec(), vec![3]);
    assert_eq!(list.pop_front(), Ok(3));
    assert!(list.is_empty());
}

#[test]
fn linked_list_reverse_updates_tail() {
    // Bug: reversing links but not swapping head and tail makes push_back
    // append after the old tail, which is now the first node.
    let mut list: LinkedList<i32> = [1, 2, 3].into_iter().collect();
    list.reverse();
    list.push_back(0);
    assert_eq!(list.to_vec(), vec![3, 2, 1, 0]);
}

#[test]
fn dynamic_array_rejected_insert_does_not_grow() {
    // Bug: growing before validating the index means a failed insert still
    // doubles the capacity, which shows up in the `capacity` fixtures.
    let mut array: DynamicArray<i32> = [1, 2, 3, 4].into_iter().collect();
    assert!(array.insert(9, 0).is_err());
    assert_eq!(array.capacity(), 4);
    assert_eq!(array.to_vec(), vec![1, 2, 3, 4]);
}
