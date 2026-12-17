//go:build integration

// Integration tests: datastructures heap heapsort.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/algorithms/sorting/heapsort"
	"tutorials/dsa/datastructures/heap"
)

// TestDSHeapDrainEqualsHeapSort: heapify + drain on the min-heap IS heap
// sort, so it must equal the sorting lesson's HeapSort; the max-heap gives
// the same order reversed, and the stable priority queue keyed by value
// keeps equal values in input order.
func TestDSHeapDrainEqualsHeapSort(t *testing.T) {
	for seed := int64(1); seed <= 20; seed++ {
		xs := randomInts(seed, int(seed)*17, 50)
		want := heapsort.HeapSort(xs)

		minHeap := heap.NewMin[int]()
		minHeap.Heapify(xs)
		if got := minHeap.Drain(); !slices.Equal(got, want) {
			t.Fatalf("seed %d: min-heap drain %v, HeapSort %v", seed, got, want)
		}

		maxHeap := heap.NewMax[int]()
		for _, x := range xs {
			maxHeap.Push(x)
		}
		desc := maxHeap.Drain()
		slices.Reverse(desc)
		if !slices.Equal(desc, want) {
			t.Fatalf("seed %d: reversed max-heap drain %v, HeapSort %v", seed, desc, want)
		}

		pq := heap.NewPriorityQueue[int]()
		for i, x := range xs {
			pq.Push(x, i) // value = input position
		}
		items := pq.Drain()
		for i, it := range items {
			if it.Priority != want[i] {
				t.Fatalf("seed %d: priority queue order differs at %d", seed, i)
			}
			if i > 0 && items[i-1].Priority == it.Priority && items[i-1].Value > it.Value {
				t.Fatalf("seed %d: equal priorities %d came out of input order", seed, it.Priority)
			}
		}
	}
}
