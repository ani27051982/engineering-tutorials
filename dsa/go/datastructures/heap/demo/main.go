// Command demo walks through the heap lesson: a min-heap, a max-heap built
// with Heapify, and a stable priority queue, plus the empty-heap error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/heap/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/heap"
)

func main() {
	fmt.Println("== Min-heap ==")
	mn := heap.NewMin[int]()
	for _, x := range []int{5, 3, 8, 1, 9, 2} {
		mn.Push(x)
	}
	top, _ := mn.Peek()
	fmt.Printf("push 5, 3, 8, 1, 9, 2 -> peek %d (size %d)\n", top, mn.Size())
	x, _ := mn.Pop()
	fmt.Printf("pop -> %d\n", x)
	// Draining pops until empty, so a heap gives sorted order (heap sort).
	fmt.Printf("drain -> %v\n", mn.Drain())
	if _, err := mn.Pop(); err != nil {
		fmt.Printf("pop on empty heap -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== Max-heap ==")
	mx := heap.NewMax[int]()
	// Heapify builds the heap bottom-up in O(n), faster than n pushes.
	mx.Heapify([]int{4, 10, 3, 5, 1})
	big, _ := mx.Peek()
	fmt.Printf("heapify [4 10 3 5 1] -> peek %d\n", big)
	fmt.Printf("drain -> %v\n", mx.Drain())

	fmt.Println()
	fmt.Println("== Priority queue ==")
	pq := heap.NewPriorityQueue[string]()
	pq.Push(2, "write tests")
	pq.Push(1, "fix outage")
	pq.Push(2, "review PR")
	pq.Push(3, "lunch")
	fmt.Printf("push (2 write tests), (1 fix outage), (2 review PR), (3 lunch) -> size %d\n", pq.Size())
	// Equal priorities leave in insertion order: the queue is stable.
	for !pq.IsEmpty() {
		it, _ := pq.Pop()
		fmt.Printf("pop -> priority %d: %s\n", it.Priority, it.Value)
	}
	if _, err := pq.Peek(); err != nil {
		fmt.Printf("peek on empty queue -> error: %v\n", err)
	}
}
