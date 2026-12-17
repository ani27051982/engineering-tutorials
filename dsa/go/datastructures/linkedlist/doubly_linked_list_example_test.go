// Unit tests for the linkedlist package: doubly linked list example.
//
// Author: Animesh Kumar Dubey

package linkedlist_test

import (
	"fmt"

	"tutorials/dsa/datastructures/linkedlist"
)

// ExampleDoublyLinkedList inserts by index and walks the list both ways.
func ExampleDoublyLinkedList() {
	l := linkedlist.NewDoubly[string]()
	l.PushBack("a")
	l.PushBack("c")
	_ = l.Insert(1, "b")
	fmt.Println(l.ToSlice(), l.ToSliceReverse())

	last, _ := l.PopBack() // O(1): the tail knows its predecessor
	fmt.Println(last, l.ToSlice())
	// Output:
	// [a b c] [c b a]
	// c [a b]
}
