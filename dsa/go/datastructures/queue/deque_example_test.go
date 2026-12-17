// Unit tests for the queue package: deque example.
//
// Author: Animesh Kumar Dubey

package queue_test

import (
	"fmt"

	"tutorials/dsa/datastructures/queue"
)

// ExampleDeque uses the deque as a queue and as a stack at the same time.
func ExampleDeque() {
	d := queue.NewDeque[int]()
	d.PushBack(2)
	d.PushBack(3)
	d.PushFront(1)
	d.PushFront(0)
	d.PushBack(4) // the buffer was full: it doubles from 4 to 8
	fmt.Println(d.ToSlice(), d.Capacity())

	front, _ := d.PopFront()
	back, _ := d.PopBack()
	fmt.Println(front, back, d.ToSlice())
	// Output:
	// [0 1 2 3 4] 8
	// 0 4 [1 2 3]
}
