//go:build regression

// Regression tests: datastructures heap fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/heap"
)

// DSIntHeap is the API MinHeap[int] and MaxHeap[int] share.
type DSIntHeap interface {
	Push(x int)
	Pop() (int, error)
	Peek() (int, error)
	Heapify(xs []int)
	Drain() []int
	Size() int
	IsEmpty() bool
}

// DSIntHeapDispatcher maps the fixture's heap operations onto h.
func DSIntHeapDispatcher(h DSIntHeap) DSDispatcher {
	return func(op string, a DSArgs) (any, error) {
		switch op {
		case "push":
			return DSNoValue(func() { h.Push(a.Int(0)) })
		case "pop":
			return h.Pop()
		case "peek":
			return h.Peek()
		case "heapify":
			return DSNoValue(func() { h.Heapify(a.Ints(0)) })
		case "drain":
			return h.Drain(), nil
		case "size":
			return h.Size(), nil
		case "is_empty":
			return h.IsEmpty(), nil
		}
		return nil, unknown(op)
	}
}

// TestDSFixtureHeapMin replays datastructures/heap.json key "minheap".
func TestDSFixtureHeapMin(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/heap.json", "minheap", func(DSArgs) (DSDispatcher, error) {
		return DSIntHeapDispatcher(heap.NewMin[int]()), nil
	})
}

// TestDSFixtureHeapMax replays datastructures/heap.json key "maxheap".
func TestDSFixtureHeapMax(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/heap.json", "maxheap", func(DSArgs) (DSDispatcher, error) {
		return DSIntHeapDispatcher(heap.NewMax[int]()), nil
	})
}

// DSPriorityItem renders a priority-queue item as the fixture's
// [priority, value] pair.
func DSPriorityItem(it heap.Item[string]) []any { return []any{it.Priority, it.Value} }

// TestDSFixtureHeapPriorityQueue replays datastructures/heap.json key
// "priorityqueue".
func TestDSFixtureHeapPriorityQueue(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/heap.json", "priorityqueue", func(DSArgs) (DSDispatcher, error) {
		q := heap.NewPriorityQueue[string]()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "push":
				return DSNoValue(func() { q.Push(a.Int(0), a.Str(1)) })
			case "pop":
				it, err := q.Pop()
				return DSPriorityItem(it), err
			case "peek":
				it, err := q.Peek()
				return DSPriorityItem(it), err
			case "drain":
				out := [][]any{}
				for _, it := range q.Drain() {
					out = append(out, DSPriorityItem(it))
				}
				return out, nil
			case "size":
				return q.Size(), nil
			case "is_empty":
				return q.IsEmpty(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
