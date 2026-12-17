// Unit tests for the linkedlist package: circular linked list example.
//
// Author: Animesh Kumar Dubey

package linkedlist_test

import (
	"fmt"

	"tutorials/dsa/datastructures/linkedlist"
)

// ExampleCircularLinkedList_Josephus rotates the ring and eliminates every
// third person.
func ExampleCircularLinkedList_Josephus() {
	l := linkedlist.NewCircular[int]()
	for v := 1; v <= 7; v++ {
		l.PushBack(v)
	}
	wrapped, _ := l.Cycle(9)
	fmt.Println(wrapped)

	order, _ := l.Josephus(3)
	fmt.Println(order, l.Size())
	// Output:
	// [1 2 3 4 5 6 7 1 2]
	// [3 6 2 7 5 1 4] 0
}
