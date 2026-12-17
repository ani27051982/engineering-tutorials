//go:build regression

// Regression tests: datastructures linkedlist circular fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/linkedlist"
)

// TestDSFixtureLinkedListCircular replays datastructures/linkedlist.json key
// "circular".
func TestDSFixtureLinkedListCircular(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/linkedlist.json", "circular", func(DSArgs) (DSDispatcher, error) {
		l := linkedlist.NewCircular[int]()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "push_front":
				return DSNoValue(func() { l.PushFront(a.Int(0)) })
			case "push_back":
				return DSNoValue(func() { l.PushBack(a.Int(0)) })
			case "pop_front":
				return l.PopFront()
			case "peek_front":
				return l.PeekFront()
			case "peek_back":
				return l.PeekBack()
			case "rotate":
				return DSErrOnly(l.Rotate(a.Int(0)))
			case "cycle":
				return l.Cycle(a.Int(0))
			case "find":
				return l.Find(a.Int(0)), nil
			case "remove":
				return l.Remove(a.Int(0)), nil
			case "josephus":
				return l.Josephus(a.Int(0))
			case "size":
				return l.Size(), nil
			case "to_list":
				return l.ToSlice(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
