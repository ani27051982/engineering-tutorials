// Unit tests for min_max_heap.go in the heap package.
//
// Author: Animesh Kumar Dubey

package heap

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkHeapProperty verifies that no child comes out before its parent.
func checkHeapProperty[T any](t *testing.T, h *binaryHeap[T]) {
	t.Helper()
	for i := 1; i < len(h.items); i++ {
		if h.before(h.items[i], h.items[(i-1)/2]) {
			t.Fatalf("heap property broken at index %d", i)
		}
	}
}

func TestHeapEmptyErrors(t *testing.T) {
	minHeap, maxHeap := NewMin[int](), NewMax[int]()
	for name, f := range map[string]func() (int, error){
		"min.Pop": minHeap.Pop, "min.Peek": minHeap.Peek, "max.Pop": maxHeap.Pop, "max.Peek": maxHeap.Peek,
	} {
		if _, err := f(); !errors.Is(err, ErrEmpty) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if d := minHeap.Drain(); d == nil || len(d) != 0 {
		t.Errorf("Drain of empty heap = %#v", d)
	}
}

func TestMinHeapPushPop(t *testing.T) {
	h := NewMin[int]()
	for _, v := range []int{5, 3, 8, 1, 9, 1, -2} {
		h.Push(v)
		checkHeapProperty(t, &h.h)
	}
	if v, _ := h.Peek(); v != -2 || h.Size() != 7 {
		t.Fatalf("Peek = %d size %d", v, h.Size())
	}
	if got := h.Drain(); !slices.Equal(got, []int{-2, 1, 1, 3, 5, 8, 9}) || !h.IsEmpty() {
		t.Fatalf("Drain = %v", got)
	}
}

func TestMaxHeapPushPop(t *testing.T) {
	h := NewMax[string]()
	for _, v := range []string{"pear", "apple", "zucchini", "fig"} {
		h.Push(v)
		checkHeapProperty(t, &h.h)
	}
	if got := h.Drain(); !slices.Equal(got, []string{"zucchini", "pear", "fig", "apple"}) {
		t.Fatalf("Drain = %v", got)
	}
}

func TestHeapifyReplacesContentsAndCopies(t *testing.T) {
	h := NewMin[int]()
	h.Push(100)
	input := []int{4, 2, 7, 1}
	h.Heapify(input)
	checkHeapProperty(t, &h.h)
	input[0] = -50 // the heap must not share the caller's slice
	if got := h.Drain(); !slices.Equal(got, []int{1, 2, 4, 7}) {
		t.Fatalf("Drain after Heapify = %v (100 must be gone)", got)
	}
	h.Heapify(nil)
	if !h.IsEmpty() {
		t.Fatal("Heapify(nil) must empty the heap")
	}
}

func TestHeapsortViaHeapRandom(t *testing.T) {
	rng := rand.New(rand.NewSource(11))
	for n := 0; n < 60; n++ {
		xs := make([]int, n)
		for i := range xs {
			xs[i] = rng.Intn(20)
		}
		minHeap, maxHeap := NewMin[int](), NewMax[int]()
		minHeap.Heapify(xs)
		checkHeapProperty(t, &minHeap.h)
		for _, x := range xs {
			maxHeap.Push(x)
		}
		want := slices.Clone(xs)
		slices.Sort(want)
		if got := minHeap.Drain(); !slices.Equal(got, want) {
			t.Fatalf("min drain %v, want %v", got, want)
		}
		slices.Reverse(want)
		if got := maxHeap.Drain(); !slices.Equal(got, want) {
			t.Fatalf("max drain %v, want %v", got, want)
		}
	}
}
