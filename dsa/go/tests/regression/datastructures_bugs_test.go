//go:build regression

// Regression tests: datastructures bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/datastructures/array"
	"tutorials/dsa/datastructures/binarysearchtree"
	"tutorials/dsa/datastructures/linkedlist"
	"tutorials/dsa/datastructures/queue"
)

// Named bug regressions for the data structures. Each test is named after
// the bug it guards against: if one fails, the name tells you which mistake
// came back. A new data structure adds its own
// datastructures_<topic>_bugs_test.go instead of editing this file.

// Bug: growing a circular buffer by copying the old slice as-is puts the
// wrapped segment (at the start of the old buffer) before the older
// elements, scrambling FIFO order.
func TestQueueWrapThenGrowKeepsOrder(t *testing.T) {
	q := queue.New[int]()
	for i := 0; i < 3; i++ {
		q.Enqueue(i)
	}
	_, _ = q.Dequeue()
	_, _ = q.Dequeue() // head now sits in the middle of the buffer
	for i := 3; i < 20; i++ {
		q.Enqueue(i) // wraps, then grows twice while wrapped
	}
	for want := 2; want < 20; want++ {
		if got, err := q.Dequeue(); err != nil || got != want {
			t.Fatalf("Dequeue = %d, %v; want %d", got, err, want)
		}
	}
}

// Bug: removing a root with two children by splicing in the wrong subtree,
// or forgetting to delete the successor from the right subtree afterwards
// (leaving a duplicate value in the tree).
func TestBSTRemoveRootWithTwoChildrenUsesSuccessor(t *testing.T) {
	tree := binarysearchtree.New()
	for _, v := range []int{50, 30, 70, 60, 80, 65} {
		tree.Insert(v)
	}
	if !tree.Remove(50) {
		t.Fatal("Remove(50) = false")
	}
	if got := tree.PreOrder(); !slices.Equal(got, []int{60, 30, 70, 65, 80}) {
		t.Fatalf("PreOrder = %v; the in-order successor 60 should replace the root", got)
	}
	if got := tree.InOrder(); !slices.Equal(got, []int{30, 60, 65, 70, 80}) || tree.Size() != 5 {
		t.Fatalf("InOrder = %v, Size = %d; successor must not be duplicated", got, tree.Size())
	}
}

// Bug: PopBack on a one-element list clears head but leaves tail pointing at
// the removed node, so the next PushBack links onto a detached node and the
// value disappears.
func TestLinkedListPopBackLastElementResetsTail(t *testing.T) {
	l := linkedlist.New[int]()
	l.PushBack(1)
	_, _ = l.PopBack()
	l.PushBack(2)
	l.PushBack(3)
	if got := l.ToSlice(); !slices.Equal(got, []int{2, 3}) {
		t.Fatalf("ToSlice = %v, want [2 3]", got)
	}
}

// Bug: Remove of the tail node forgets to move the tail pointer back, so the
// next PushBack appends to a node that is no longer in the list.
func TestLinkedListRemoveTailMovesTailPointer(t *testing.T) {
	l := linkedlist.New[int]()
	for _, v := range []int{1, 2, 3} {
		l.PushBack(v)
	}
	l.Remove(3)
	l.PushBack(4)
	if got := l.ToSlice(); !slices.Equal(got, []int{1, 2, 4}) {
		t.Fatalf("ToSlice = %v, want [1 2 4]", got)
	}
}

// Bug: validating the index AFTER growing makes a failed Insert change the
// capacity, which the shared fixtures would catch only indirectly.
func TestDynamicArrayFailedInsertDoesNotGrow(t *testing.T) {
	a := array.New[int]()
	for i := 0; i < array.InitialCapacity; i++ {
		a.Push(i)
	}
	if err := a.Insert(a.Size()+1, 99); err == nil {
		t.Fatal("Insert past the end succeeded")
	}
	if a.Capacity() != array.InitialCapacity {
		t.Fatalf("Capacity = %d after a failed insert", a.Capacity())
	}
}
