// Command demo walks through the queue lesson: the ring-buffer queue (first
// in, first out) and the double-ended deque, including wrap-around, growth and
// the errors for an empty queue and a bad index.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/queue/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/queue"
)

func main() {
	fmt.Println("== Queue ==")
	q := queue.New[string]()
	for _, s := range []string{"a", "b", "c"} {
		q.Enqueue(s)
	}
	fmt.Printf("enqueue a, b, c -> size %d\n", q.Size())
	head, _ := q.Peek()
	fmt.Printf("peek -> %s\n", head)
	x, _ := q.Dequeue()
	fmt.Printf("dequeue -> %s (size %d)\n", x, q.Size())
	// The freed slot at the front is reused: the ring buffer wraps around.
	q.Enqueue("d")
	q.Enqueue("e")
	out := []string{}
	for !q.IsEmpty() {
		v, _ := q.Dequeue()
		out = append(out, v)
	}
	fmt.Printf("enqueue d, e then drain -> %v (first in, first out)\n", out)
	if _, err := q.Dequeue(); err != nil {
		fmt.Printf("dequeue on empty queue -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== Deque ==")
	d := queue.NewDeque[int]()
	d.PushBack(2)
	d.PushBack(3)
	d.PushFront(1)
	d.PushFront(0)
	fmt.Printf("pushBack 2, 3; pushFront 1, 0 -> %v (capacity %d)\n", d.ToSlice(), d.Capacity())
	// A fifth element doubles the buffer and unwraps it into order.
	d.PushBack(4)
	fmt.Printf("pushBack 4 -> %v (capacity %d)\n", d.ToSlice(), d.Capacity())
	f, _ := d.PopFront()
	b, _ := d.PopBack()
	fmt.Printf("popFront -> %d, popBack -> %d, deque %v\n", f, b, d.ToSlice())
	g, _ := d.Get(1)
	fmt.Printf("get(1) -> %d\n", g)
	if _, err := d.Get(5); err != nil {
		fmt.Printf("get(5) -> error: %v\n", err)
	}
}
