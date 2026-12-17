//! Linked list + dynamic array + merge sort: a round trip
//! linked list -> dynamic array -> merge sort -> linked list.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::datastructures::array::DynamicArray;
use dsa::datastructures::linkedlist::LinkedList;
use dsa::DsaError;

#[test]
fn linked_list_to_array_to_merge_sort_round_trip() -> Result<(), DsaError> {
    let mut rng = SplitMix64::new(11);
    for _ in 0..30 {
        let len = rng.index(50);
        let values = rng.vec(len, -100, 100);

        let mut list = LinkedList::new();
        for &v in &values {
            list.push_back(v);
        }
        // List -> array by draining from the front, which empties the list.
        let mut array = DynamicArray::new();
        while let Ok(v) = list.pop_front() {
            array.push(v);
        }
        assert!(list.is_empty());
        assert_eq!(array.to_vec(), values);
        assert!(array.capacity() >= array.len());

        let sorted = merge_sort(&array.to_vec());
        // Back into a list, then reverse it: it must come out descending.
        let mut back: LinkedList<i64> = sorted.iter().copied().collect();
        assert_eq!(back.to_vec(), sorted);
        back.reverse();
        let mut descending = sorted.clone();
        descending.reverse();
        assert_eq!(back.to_vec(), descending);
        if let Some(first) = sorted.first() {
            assert_eq!(back.pop_back()?, *first);
        }
    }
    Ok(())
}
