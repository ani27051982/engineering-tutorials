//go:build integration

// Integration tests: datastructures stack queue.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/datastructures/queue"
	"tutorials/dsa/datastructures/stack"
)

// TestReverseQueueWithStack drains a queue into a stack and back: FIFO in,
// LIFO out, so the queue ends up reversed. Enough elements are used to make
// both containers grow, and the queue is wrapped first.
func TestReverseQueueWithStack(t *testing.T) {
	q := queue.New[int]()
	for i := 0; i < 3; i++ {
		q.Enqueue(-1) // filler that is dequeued, so head moves and later writes wrap
	}
	for i := 0; i < 3; i++ {
		_, _ = q.Dequeue()
	}
	for i := 1; i <= 10; i++ {
		q.Enqueue(i)
	}

	s := stack.New[int]()
	for !q.IsEmpty() {
		x, err := q.Dequeue()
		if err != nil {
			t.Fatal(err)
		}
		s.Push(x)
	}
	for !s.IsEmpty() {
		x, _ := s.Pop()
		q.Enqueue(x)
	}

	var got []int
	for !q.IsEmpty() {
		x, _ := q.Dequeue()
		got = append(got, x)
	}
	if want := []int{10, 9, 8, 7, 6, 5, 4, 3, 2, 1}; !slices.Equal(got, want) {
		t.Fatalf("reversed queue = %v, want %v", got, want)
	}
}
