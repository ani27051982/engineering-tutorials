//go:build regression

// Regression tests: datastructures stack fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/stack"
)

// TestFixtureStack replays datastructures/stack.json. The dispatcher maps
// the fixture's snake_case operation names to Go method names.
func TestFixtureStack(t *testing.T) {
	runScripts(t, "datastructures/stack.json", func() dispatcher {
		s := stack.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "push":
				s.Push(args[0])
				return nil, nil
			case "pop":
				return s.Pop()
			case "peek":
				return s.Peek()
			case "size":
				return s.Size(), nil
			case "is_empty":
				return s.IsEmpty(), nil
			}
			return nil, unknown(op)
		}
	})
}
