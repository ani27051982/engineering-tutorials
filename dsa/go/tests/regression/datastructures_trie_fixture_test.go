//go:build regression

// Regression tests: datastructures trie fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/trie"
)

// TestDSFixtureTrie replays datastructures/trie.json key "cases" (string
// arguments, which the shared runScripts does not support).
func TestDSFixtureTrie(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/trie.json", "cases", func(DSArgs) (DSDispatcher, error) {
		tr := trie.New()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "insert":
				return tr.Insert(a.Str(0)), nil
			case "search":
				return tr.Search(a.Str(0)), nil
			case "starts_with":
				return tr.StartsWith(a.Str(0)), nil
			case "count_prefix":
				return tr.CountPrefix(a.Str(0)), nil
			case "autocomplete":
				return tr.Autocomplete(a.Str(0)), nil
			case "delete":
				return tr.Delete(a.Str(0)), nil
			case "size":
				return tr.Size(), nil
			case "node_count":
				return tr.NodeCount(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
