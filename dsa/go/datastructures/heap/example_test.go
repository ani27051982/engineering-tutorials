// Runnable examples for the heap package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package heap_test

import (
	"fmt"

	"tutorials/dsa/datastructures/heap"
)

// Example shows a min-heap built in O(n), a max-heap and a stable priority
// queue.
func Example() {
	minHeap := heap.NewMin[int]()
	minHeap.Heapify([]int{5, 3, 8, 1})
	smallest, _ := minHeap.Peek()
	fmt.Println(smallest, minHeap.Drain())

	maxHeap := heap.NewMax[int]()
	for _, v := range []int{5, 3, 8, 1} {
		maxHeap.Push(v)
	}
	largest, _ := maxHeap.Pop()
	fmt.Println(largest)

	tasks := heap.NewPriorityQueue[string]()
	tasks.Push(2, "write")
	tasks.Push(1, "plan")
	tasks.Push(2, "review") // same priority as "write": comes out after it
	fmt.Println(tasks.Drain())
	// Output:
	// 1 [1 3 5 8]
	// 8
	// [{1 plan} {2 write} {2 review}]
}
