//go:build regression

// Regression tests: datastructures array fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/array"
)

// TestFixtureArray replays datastructures/array.json. The dispatcher maps
// the fixture's snake_case operation names to Go method names.
func TestFixtureArray(t *testing.T) {
	runScripts(t, "datastructures/array.json", func() dispatcher {
		a := array.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "push":
				a.Push(args[0])
				return nil, nil
			case "get":
				return a.Get(args[0])
			case "set":
				return nil, a.Set(args[0], args[1])
			case "insert":
				return nil, a.Insert(args[0], args[1])
			case "remove":
				return a.Remove(args[0])
			case "index_of":
				return a.IndexOf(args[0]), nil
			case "size":
				return a.Size(), nil
			case "capacity":
				return a.Capacity(), nil
			case "to_list":
				return a.ToSlice(), nil
			}
			return nil, unknown(op)
		}
	})
}
