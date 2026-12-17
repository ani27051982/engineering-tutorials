//go:build regression

// Regression tests: datastructures linkedlist fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/linkedlist"
)

// TestFixtureLinkedList replays datastructures/linkedlist.json. The dispatcher maps
// the fixture's snake_case operation names to Go method names.
func TestFixtureLinkedList(t *testing.T) {
	runScripts(t, "datastructures/linkedlist.json", func() dispatcher {
		l := linkedlist.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "push_front":
				l.PushFront(args[0])
				return nil, nil
			case "push_back":
				l.PushBack(args[0])
				return nil, nil
			case "pop_front":
				return l.PopFront()
			case "pop_back":
				return l.PopBack()
			case "peek_front":
				return l.PeekFront()
			case "find":
				return l.Find(args[0]), nil
			case "remove":
				return l.Remove(args[0]), nil
			case "reverse":
				l.Reverse()
				return nil, nil
			case "size":
				return l.Size(), nil
			case "to_list":
				return l.ToSlice(), nil
			}
			return nil, unknown(op)
		}
	})
}
