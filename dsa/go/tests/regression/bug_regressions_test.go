//go:build regression

package regression

import (
	"slices"
	"testing"
	"time"

	dp "tutorials/dsa/algorithms/dynamicprogramming"
	"tutorials/dsa/algorithms/searching"
	"tutorials/dsa/algorithms/sorting"
	"tutorials/dsa/datastructures/array"
	"tutorials/dsa/datastructures/binarysearchtree"
	"tutorials/dsa/datastructures/linkedlist"
	"tutorials/dsa/datastructures/queue"
)

// Each test below is named after the bug it guards against. If one fails,
// the name tells you which mistake came back.

// withDeadline runs f in a goroutine and fails the test if it takes longer
// than limit. Used for "this became quadratic" bugs: without it, a regression
// would show up as a test that hangs until the global `go test` timeout.
//
// f reports a problem by returning a non-empty message instead of calling
// t.Error itself, because it may still be running after the test has ended.
func withDeadline(t *testing.T, limit time.Duration, f func() string) {
	t.Helper()
	result := make(chan string, 1) // buffered: a late f must not block forever
	go func() { result <- f() }()
	select {
	case msg := <-result:
		if msg != "" {
			t.Fatal(msg)
		}
	case <-time.After(limit):
		t.Fatalf("did not finish within %v: the algorithm has probably become quadratic", limit)
	}
}

// Bug: a quick sort that always picks the first (or last) element as pivot
// degenerates on already sorted input to O(n^2) time and O(n) recursion
// depth; in most languages that overflows the call stack.
func TestQuickSortOnTenThousandSortedElementsDoesNotDegrade(t *testing.T) {
	const n = 10_000
	sorted, reversed := make([]int, n), make([]int, n)
	for i := 0; i < n; i++ {
		sorted[i], reversed[i] = i, n-i
	}
	withDeadline(t, 5*time.Second, func() string {
		for _, in := range [][]int{sorted, reversed} {
			if got := sorting.QuickSort(in); !slices.IsSorted(got) || len(got) != n {
				return "QuickSort produced an unsorted result"
			}
		}
		return ""
	})
}

// Bug: a two-way partition puts all keys equal to the pivot on one side, so
// an input of identical values is quadratic. Three-way partitioning fixes it.
func TestQuickSortOnManyEqualKeysDoesNotDegrade(t *testing.T) {
	in := make([]int, 200_000) // all zeros
	withDeadline(t, 5*time.Second, func() string {
		if got := sorting.QuickSort(in); len(got) != len(in) {
			return "QuickSort lost elements"
		}
		return ""
	})
}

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

// Bug: a binary search that returns the first match it happens to hit
// instead of the leftmost one.
func TestBinarySearchReturnsLeftmostDuplicate(t *testing.T) {
	xs := make([]int, 1001)
	for i := 500; i < len(xs); i++ {
		xs[i] = 7 // the middle probe lands on a 7 that is not the first one
	}
	if got := searching.BinarySearch(xs, 7); got != 500 {
		t.Fatalf("BinarySearch = %d, want 500", got)
	}
}

// Bug: computing Fibonacci in float64 (or a 32-bit int) silently loses
// precision; fib(70) is the largest value every language in the repo must
// reproduce exactly.
func TestFibonacci70IsExact(t *testing.T) {
	const want int64 = 190392490709135
	for name, fib := range map[string]func(int) (int64, error){
		"FibonacciMemo": dp.FibonacciMemo, "FibonacciBottomUp": dp.FibonacciBottomUp,
	} {
		if got, err := fib(70); err != nil || got != want {
			t.Errorf("%s(70) = %d, %v; want %d", name, got, err, want)
		}
	}
}

// Bug: an in-place sort hidden behind a "returns a new slice" API, which
// corrupts the caller's data.
func TestSortsDoNotMutateTheirInput(t *testing.T) {
	in := []int{5, 3, 9, 1}
	for name, sortFn := range map[string]func([]int) []int{
		"InsertionSort": sorting.InsertionSort[int], "MergeSort": sorting.MergeSort[int],
		"QuickSort": sorting.QuickSort[int], "HeapSort": sorting.HeapSort[int],
		"CountingSort": sorting.CountingSort,
	} {
		_ = sortFn(in)
		if !slices.Equal(in, []int{5, 3, 9, 1}) {
			t.Fatalf("%s mutated its input to %v", name, in)
		}
	}
}
