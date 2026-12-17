//go:build regression

// Regression tests: datastructures linkedlist doubly fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/linkedlist"
)

// TestDSFixtureLinkedListDoubly replays datastructures/linkedlist.json key
// "doubly" (the "cases" key is replayed by TestFixtureLinkedList).
func TestDSFixtureLinkedListDoubly(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/linkedlist.json", "doubly", func(DSArgs) (DSDispatcher, error) {
		l := linkedlist.NewDoubly[int]()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "push_front":
				return DSNoValue(func() { l.PushFront(a.Int(0)) })
			case "push_back":
				return DSNoValue(func() { l.PushBack(a.Int(0)) })
			case "pop_front":
				return l.PopFront()
			case "pop_back":
				return l.PopBack()
			case "peek_front":
				return l.PeekFront()
			case "peek_back":
				return l.PeekBack()
			case "get":
				return l.Get(a.Int(0))
			case "insert":
				return DSErrOnly(l.Insert(a.Int(0), a.Int(1)))
			case "remove_at":
				return l.RemoveAt(a.Int(0))
			case "find":
				return l.Find(a.Int(0)), nil
			case "remove":
				return l.Remove(a.Int(0)), nil
			case "reverse":
				return DSNoValue(l.Reverse)
			case "size":
				return l.Size(), nil
			case "to_list":
				return l.ToSlice(), nil
			case "to_list_reverse":
				return l.ToSliceReverse(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
