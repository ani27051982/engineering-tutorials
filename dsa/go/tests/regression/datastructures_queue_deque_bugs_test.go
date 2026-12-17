//go:build regression

// Regression tests: datastructures queue deque bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"slices"
	"testing"

	"tutorials/dsa/datastructures/queue"
)

// Named bug regressions for the deque (circular buffer, both ends).

// Bug (deque_push_front_wraps_below_zero): Go's % keeps the sign, so
// (0 - 1) % cap is -1 and PushFront on a fresh deque indexed slot -1.
func TestDSDequePushFrontWrapsBelowZero(t *testing.T) {
	d := queue.NewDeque[int]()
	d.PushFront(1) // head must wrap to cap-1, not -1
	d.PushFront(0)
	d.PushBack(2)
	if got := d.ToSlice(); !slices.Equal(got, []int{0, 1, 2}) {
		t.Fatalf("ToSlice = %v, want [0 1 2]", got)
	}
}

// Bug (deque_grow_while_wrapped_keeps_order): growing copied the raw buffer
// instead of unrolling it, scrambling a wrapped deque.
func TestDSDequeGrowWhileWrappedKeepsOrder(t *testing.T) {
	d := queue.NewDeque[int]()
	d.PushBack(3)
	d.PushBack(4)
	d.PushFront(2)
	d.PushFront(1) // full (capacity 4) and wrapped
	d.PushFront(0) // grows while wrapped
	d.PushBack(5)
	if got := d.ToSlice(); !slices.Equal(got, []int{0, 1, 2, 3, 4, 5}) || d.Capacity() != 8 {
		t.Fatalf("ToSlice = %v capacity %d, want [0 1 2 3 4 5] capacity 8", got, d.Capacity())
	}
}

// Bug (deque_pop_back_index_uses_head_plus_size_minus_one): PopBack read
// slot size-1, which is the back only while head == 0.
func TestDSDequePopBackIndexUsesHeadPlusSizeMinusOne(t *testing.T) {
	d := queue.NewDeque[int]()
	for v := 1; v <= 3; v++ {
		d.PushBack(v)
	}
	_, _ = d.PopFront() // head = 1
	d.PushBack(4)
	d.PushBack(5) // wraps into slot 0
	for _, want := range []int{5, 4, 3, 2} {
		if got, err := d.PopBack(); err != nil || got != want {
			t.Fatalf("PopBack = %d, %v; want %d", got, err, want)
		}
	}
}
