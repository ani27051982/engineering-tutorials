//go:build regression

// Regression tests: datastructures hashtable fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/hashtable"
)

// DSHashTable is the API both hash tables share; the fixture keys
// "chaining" and "linearprobing" hold the same scripts.
type DSHashTable interface {
	Put(key, value int) bool
	Get(key int) (int, error)
	Contains(key int) bool
	Remove(key int) bool
	Size() int
	IsEmpty() bool
	Capacity() int
	Keys() []int
	Items() []hashtable.Entry
}

// DSHashTableDispatcher maps the fixture's operations onto h.
func DSHashTableDispatcher(h DSHashTable) DSDispatcher {
	return func(op string, a DSArgs) (any, error) {
		switch op {
		case "put":
			return h.Put(a.Int(0), a.Int(1)), nil
		case "get":
			return h.Get(a.Int(0))
		case "contains":
			return h.Contains(a.Int(0)), nil
		case "remove":
			return h.Remove(a.Int(0)), nil
		case "size":
			return h.Size(), nil
		case "is_empty":
			return h.IsEmpty(), nil
		case "capacity":
			return h.Capacity(), nil
		case "keys":
			return h.Keys(), nil
		case "items":
			pairs := [][2]int{}
			for _, e := range h.Items() {
				pairs = append(pairs, [2]int{e.Key, e.Value})
			}
			return pairs, nil
		}
		return nil, unknown(op)
	}
}

// TestDSFixtureHashTableChaining replays datastructures/hashtable.json key
// "chaining".
func TestDSFixtureHashTableChaining(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/hashtable.json", "chaining", func(DSArgs) (DSDispatcher, error) {
		return DSHashTableDispatcher(hashtable.NewChaining()), nil
	})
}

// TestDSFixtureHashTableLinearProbing replays datastructures/hashtable.json
// key "linearprobing".
func TestDSFixtureHashTableLinearProbing(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/hashtable.json", "linearprobing", func(DSArgs) (DSDispatcher, error) {
		return DSHashTableDispatcher(hashtable.NewLinearProbing()), nil
	})
}
