// Unit tests for priority_queue.go in the heap package.
//
// Author: Animesh Kumar Dubey

package heap

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

func TestPriorityQueueEmpty(t *testing.T) {
	q := NewPriorityQueue[string]()
	if _, err := q.Pop(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Pop: %v", err)
	}
	if _, err := q.Peek(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Peek: %v", err)
	}
	if d := q.Drain(); d == nil || len(d) != 0 || !q.IsEmpty() {
		t.Errorf("Drain = %#v", d)
	}
}

func TestPriorityQueueOrderAndStability(t *testing.T) {
	q := NewPriorityQueue[string]()
	q.Push(2, "b1")
	q.Push(1, "a1")
	q.Push(2, "b2")
	q.Push(-1, "z")
	q.Push(1, "a2")
	if it, _ := q.Peek(); it != (Item[string]{-1, "z"}) || q.Size() != 5 {
		t.Fatalf("Peek = %+v", it)
	}
	want := []Item[string]{{-1, "z"}, {1, "a1"}, {1, "a2"}, {2, "b1"}, {2, "b2"}}
	if got := q.Drain(); !slices.Equal(got, want) {
		t.Fatalf("Drain = %v", got)
	}
}

func TestPriorityQueueSequenceIsNeverReset(t *testing.T) {
	q := NewPriorityQueue[int]()
	q.Push(1, 0)
	_, _ = q.Pop()
	q.Push(1, 1) // pushed after a drain: still later than the next one
	q.Push(1, 2)
	if got := q.Drain(); got[0].Value != 1 || got[1].Value != 2 {
		t.Fatalf("Drain = %v", got)
	}
}

// TestPriorityQueueMatchesStableSort compares against slices.SortStableFunc.
func TestPriorityQueueMatchesStableSort(t *testing.T) {
	rng := rand.New(rand.NewSource(2))
	q := NewPriorityQueue[int]()
	var items []Item[int]
	for i := 0; i < 500; i++ {
		it := Item[int]{rng.Intn(5), i}
		items = append(items, it)
		q.Push(it.Priority, it.Value)
		checkHeapProperty(t, &q.h)
	}
	slices.SortStableFunc(items, func(a, b Item[int]) int { return a.Priority - b.Priority })
	if got := q.Drain(); !slices.Equal(got, items) {
		t.Fatal("priority queue order differs from a stable sort by priority")
	}
}
