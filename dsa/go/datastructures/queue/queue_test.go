// Unit tests for queue.go in the queue package.
//
// Author: Animesh Kumar Dubey

package queue

import (
	"errors"
	"testing"
)

func TestEmptyQueue(t *testing.T) {
	q := New[int]()
	if !q.IsEmpty() || q.Size() != 0 {
		t.Fatal("new queue is not empty")
	}
	if _, err := q.Dequeue(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Dequeue: %v", err)
	}
	if _, err := q.Peek(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Peek: %v", err)
	}
}

func TestFIFOOrder(t *testing.T) {
	q := New[int]()
	for i := 1; i <= 3; i++ {
		q.Enqueue(i)
	}
	if front, _ := q.Peek(); front != 1 {
		t.Fatalf("Peek = %d", front)
	}
	for want := 1; want <= 3; want++ {
		got, err := q.Dequeue()
		if err != nil || got != want {
			t.Fatalf("Dequeue = %d, %v; want %d", got, err, want)
		}
	}
	if !q.IsEmpty() {
		t.Fatal("queue should be empty")
	}
}

func TestWrapAroundWithoutGrowing(t *testing.T) {
	q := New[int]()
	for i := 0; i < 3; i++ {
		q.Enqueue(i)
	}
	_, _ = q.Dequeue()
	_, _ = q.Dequeue()
	q.Enqueue(3)
	q.Enqueue(4) // this write wraps to index 0
	if len(q.buf) != InitialCapacity {
		t.Fatalf("buffer grew to %d; wrapping should reuse slots", len(q.buf))
	}
	for want := 2; want <= 4; want++ {
		if got, _ := q.Dequeue(); got != want {
			t.Fatalf("Dequeue = %d, want %d", got, want)
		}
	}
}

func TestWrapThenGrowKeepsOrder(t *testing.T) {
	q := New[int]()
	q.Enqueue(1)
	q.Enqueue(2)
	q.Enqueue(3)
	_, _ = q.Dequeue()
	_, _ = q.Dequeue() // head is now 2
	for x := 4; x <= 8; x++ {
		q.Enqueue(x) // wraps, then grows while wrapped
	}
	if q.head != 0 {
		t.Fatalf("grow should reset head to 0, got %d", q.head)
	}
	for want := 3; want <= 8; want++ {
		if got, _ := q.Dequeue(); got != want {
			t.Fatalf("Dequeue = %d, want %d", got, want)
		}
	}
}

func TestDequeueClearsSlot(t *testing.T) {
	q := New[*int]()
	v := 1
	q.Enqueue(&v)
	_, _ = q.Dequeue()
	for i, p := range q.buf {
		if p != nil {
			t.Fatalf("slot %d still references a dequeued value", i)
		}
	}
}

func TestManyOperations(t *testing.T) {
	q := New[int]()
	next := 0
	// Interleave enqueues and dequeues so head travels around many times.
	for round := 0; round < 100; round++ {
		for i := 0; i < 3; i++ {
			q.Enqueue(round*3 + i)
		}
		for i := 0; i < 2; i++ {
			got, _ := q.Dequeue()
			if got != next {
				t.Fatalf("round %d: got %d want %d", round, got, next)
			}
			next++
		}
	}
	if q.Size() != 100 {
		t.Fatalf("Size = %d, want 100", q.Size())
	}
}
