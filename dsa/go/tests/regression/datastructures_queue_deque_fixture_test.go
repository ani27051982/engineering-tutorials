//go:build regression

// Regression tests: datastructures queue deque fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/queue"
)

// TestDSFixtureQueueDeque replays datastructures/queue.json key "deque" (the
// "cases" key is replayed by TestFixtureQueue).
func TestDSFixtureQueueDeque(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/queue.json", "deque", func(DSArgs) (DSDispatcher, error) {
		d := queue.NewDeque[int]()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "push_front":
				return DSNoValue(func() { d.PushFront(a.Int(0)) })
			case "push_back":
				return DSNoValue(func() { d.PushBack(a.Int(0)) })
			case "pop_front":
				return d.PopFront()
			case "pop_back":
				return d.PopBack()
			case "peek_front":
				return d.PeekFront()
			case "peek_back":
				return d.PeekBack()
			case "get":
				return d.Get(a.Int(0))
			case "size":
				return d.Size(), nil
			case "is_empty":
				return d.IsEmpty(), nil
			case "capacity":
				return d.Capacity(), nil
			case "to_list":
				return d.ToSlice(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
