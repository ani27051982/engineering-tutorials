// Command demo walks through the linked list lesson: the singly linked list,
// the doubly linked list and the circular linked list (with the Josephus
// problem), including an empty-list error and an index error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/linkedlist/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/linkedlist"
)

func main() {
	fmt.Println("== Singly linked list ==")
	l := linkedlist.New[int]()
	l.PushBack(2)
	l.PushBack(3)
	l.PushFront(1)
	fmt.Printf("pushBack 2, 3; pushFront 1 -> %v (size %d)\n", l.ToSlice(), l.Size())
	fmt.Printf("find(3) -> %d, find(9) -> %d\n", l.Find(3), l.Find(9))
	// Reverse re-points every next pointer in one pass, no extra list.
	l.Reverse()
	fmt.Printf("reverse -> %v\n", l.ToSlice())
	back, _ := l.PopBack()
	fmt.Printf("popBack -> %d, list %v\n", back, l.ToSlice())
	fmt.Printf("remove(2) -> %v, list %v\n", l.Remove(2), l.ToSlice())
	front, _ := l.PopFront()
	fmt.Printf("popFront -> %d, list %v\n", front, l.ToSlice())
	if _, err := l.PopFront(); err != nil {
		fmt.Printf("popFront on empty list -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== Doubly linked list ==")
	d := linkedlist.NewDoubly[string]()
	for _, s := range []string{"b", "c", "d"} {
		d.PushBack(s)
	}
	d.PushFront("a")
	fmt.Printf("pushBack b, c, d; pushFront a -> %v\n", d.ToSlice())
	_ = d.Insert(2, "x")
	fmt.Printf("insert(2, x) -> %v\n", d.ToSlice())
	// Each node knows its predecessor, so walking backwards is free.
	fmt.Printf("toSliceReverse -> %v\n", d.ToSliceReverse())
	got, _ := d.RemoveAt(2)
	last, _ := d.PopBack()
	fmt.Printf("removeAt(2) -> %s, popBack -> %s, list %v\n", got, last, d.ToSlice())
	if _, err := d.Get(10); err != nil {
		fmt.Printf("get(10) -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== Circular linked list ==")
	c := linkedlist.NewCircular[int]()
	for i := 1; i <= 5; i++ {
		c.PushBack(i)
	}
	fmt.Printf("pushBack 1..5 -> %v\n", c.ToSlice())
	_ = c.Rotate(2)
	fmt.Printf("rotate(2) -> %v\n", c.ToSlice())
	// Cycle keeps walking past the tail because the tail points back to the head.
	cyc, _ := c.Cycle(8)
	fmt.Printf("cycle(8) -> %v\n", cyc)
	j := linkedlist.NewCircular[int]()
	for i := 1; i <= 7; i++ {
		j.PushBack(i)
	}
	order, _ := j.Josephus(3)
	fmt.Printf("josephus(k=3) on 1..7 -> elimination order %v\n", order)
	if err := c.Rotate(-1); err != nil {
		fmt.Printf("rotate(-1) -> error: %v\n", err)
	}
}
