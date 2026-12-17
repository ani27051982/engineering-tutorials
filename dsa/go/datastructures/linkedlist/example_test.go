// Runnable examples for the linkedlist package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package linkedlist_test

import (
	"fmt"

	"tutorials/dsa/datastructures/linkedlist"
)

// Example builds a list from both ends, reverses it and pops from the back.
func Example() {
	l := linkedlist.New[string]()
	l.PushBack("b")
	l.PushBack("c")
	l.PushFront("a")
	l.Reverse()
	fmt.Println(l.ToSlice())

	last, _ := l.PopBack()
	fmt.Println(last, l.ToSlice(), l.Find("c"))
	// Output:
	// [c b a]
	// a [c b] 0
}
