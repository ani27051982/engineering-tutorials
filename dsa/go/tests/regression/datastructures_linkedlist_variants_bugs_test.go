//go:build regression

// Regression tests: datastructures linkedlist variants bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"slices"
	"testing"
	"time"

	"tutorials/dsa/datastructures/linkedlist"
)

// Named bug regressions for the doubly and circular linked lists. The
// singly list's bugs live in datastructures_bugs_test.go.

// Bug (doubly_pop_last_node_clears_both_head_and_tail): popping the only
// node cleared head but not tail (or the reverse), so the backwards walk
// still showed the removed value.
func TestDSDoublyPopLastNodeClearsBothHeadAndTail(t *testing.T) {
	for _, popBack := range []bool{false, true} {
		l := linkedlist.NewDoubly[int]()
		l.PushBack(7)
		if popBack {
			_, _ = l.PopBack()
		} else {
			_, _ = l.PopFront()
		}
		if f, r := l.ToSlice(), l.ToSliceReverse(); len(f) != 0 || len(r) != 0 {
			t.Fatalf("popBack=%v: after popping the only node ToSlice=%v ToSliceReverse=%v", popBack, f, r)
		}
		l.PushFront(8)
		if f, r := l.ToSlice(), l.ToSliceReverse(); !slices.Equal(f, []int{8}) || !slices.Equal(r, []int{8}) {
			t.Fatalf("popBack=%v: after a new push ToSlice=%v ToSliceReverse=%v", popBack, f, r)
		}
	}
}

// Bug (doubly_insert_middle_fixes_both_back_links): Insert in the middle set
// before.next = node but forgot after.prev = node, so the backwards walk
// skipped the new node.
func TestDSDoublyInsertMiddleFixesBothBackLinks(t *testing.T) {
	l := linkedlist.NewDoubly[int]()
	for _, v := range []int{1, 2, 4, 5} {
		l.PushBack(v)
	}
	if err := l.Insert(2, 3); err != nil {
		t.Fatal(err)
	}
	if got := l.ToSliceReverse(); !slices.Equal(got, []int{5, 4, 3, 2, 1}) {
		t.Fatalf("ToSliceReverse = %v, want [5 4 3 2 1]", got)
	}
	if v, _ := l.Get(3); v != 4 { // index 3 is reached from the tail end
		t.Fatalf("Get(3) = %d, want 4", v)
	}
}

// Bug (doubly_reverse_swaps_head_and_tail): Reverse swapped every node's
// links but kept the old head and tail, so the list looked one node long.
func TestDSDoublyReverseSwapsHeadAndTail(t *testing.T) {
	l := linkedlist.NewDoubly[int]()
	for _, v := range []int{1, 2, 3} {
		l.PushBack(v)
	}
	l.Reverse()
	front, _ := l.PeekFront()
	back, _ := l.PeekBack()
	if front != 3 || back != 1 || !slices.Equal(l.ToSlice(), []int{3, 2, 1}) || !slices.Equal(l.ToSliceReverse(), []int{1, 2, 3}) {
		t.Fatalf("after Reverse: front=%d back=%d ToSlice=%v ToSliceReverse=%v", front, back, l.ToSlice(), l.ToSliceReverse())
	}
}

// Bug (circular_remove_tail_moves_tail_back): removing the tail node left
// tail pointing at the detached node, so PeekBack and PushBack used it.
func TestDSCircularRemoveTailMovesTailBack(t *testing.T) {
	l := linkedlist.NewCircular[int]()
	for _, v := range []int{1, 2, 3} {
		l.PushBack(v)
	}
	l.Remove(3)
	if back, _ := l.PeekBack(); back != 2 {
		t.Fatalf("PeekBack after removing the tail = %d, want 2", back)
	}
	l.PushBack(4)
	if got, _ := l.Cycle(6); !slices.Equal(got, []int{1, 2, 4, 1, 2, 4}) {
		t.Fatalf("Cycle(6) = %v, want [1 2 4 1 2 4]", got)
	}
}

// Bug (circular_single_node_points_to_itself): a lone node must point to
// itself (Cycle repeats it) and popping it must leave the list empty.
func TestDSCircularSingleNodePointsToItself(t *testing.T) {
	l := linkedlist.NewCircular[int]()
	l.PushFront(9)
	if got, _ := l.Cycle(3); !slices.Equal(got, []int{9, 9, 9}) {
		t.Fatalf("Cycle(3) on one node = %v, want [9 9 9]", got)
	}
	if v, err := l.PopFront(); v != 9 || err != nil {
		t.Fatalf("PopFront = %d, %v", v, err)
	}
	if _, err := l.PeekBack(); err == nil || l.Size() != 0 || len(l.ToSlice()) != 0 {
		t.Fatalf("list not empty after popping its only node: size %d", l.Size())
	}
}

// Bug (circular_rotate_uses_k_mod_size): Rotate stepped k times instead of
// k mod n, so a huge k hung; Rotate(13) on five elements equals Rotate(3).
func TestDSCircularRotateUsesKModSize(t *testing.T) {
	withDeadline(t, 2*time.Second, func() string {
		l := linkedlist.NewCircular[int]()
		for v := 1; v <= 5; v++ {
			l.PushBack(v)
		}
		if err := l.Rotate(13); err != nil {
			return err.Error()
		}
		if got := l.ToSlice(); !slices.Equal(got, []int{4, 5, 1, 2, 3}) {
			return fmt.Sprintf("Rotate(13) gave %v, want [4 5 1 2 3]", got)
		}
		if err := l.Rotate(1 << 50); err != nil { // 2^50 mod 5 = 4
			return err.Error()
		}
		if got := l.ToSlice(); !slices.Equal(got, []int{3, 4, 5, 1, 2}) {
			return fmt.Sprintf("Rotate(2^50) gave %v, want [3 4 5 1 2]", got)
		}
		return ""
	})
}
