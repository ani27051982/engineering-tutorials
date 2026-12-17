//go:build regression

// Regression tests: datastructures queue fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/queue"
)

// TestFixtureQueue replays datastructures/queue.json. The dispatcher maps
// the fixture's snake_case operation names to Go method names.
func TestFixtureQueue(t *testing.T) {
	runScripts(t, "datastructures/queue.json", func() dispatcher {
		q := queue.New[int]()
		return func(op string, args []int) (any, error) {
			switch op {
			case "enqueue":
				q.Enqueue(args[0])
				return nil, nil
			case "dequeue":
				return q.Dequeue()
			case "peek":
				return q.Peek()
			case "size":
				return q.Size(), nil
			case "is_empty":
				return q.IsEmpty(), nil
			}
			return nil, unknown(op)
		}
	})
}
