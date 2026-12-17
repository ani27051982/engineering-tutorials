//go:build regression

// Regression tests: datastructures binarysearchtree fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/binarysearchtree"
)

// TestFixtureBinarySearchTree replays datastructures/binarysearchtree.json. The dispatcher maps
// the fixture's snake_case operation names to Go method names.
func TestFixtureBinarySearchTree(t *testing.T) {
	runScripts(t, "datastructures/binarysearchtree.json", func() dispatcher {
		tree := binarysearchtree.New()
		return func(op string, args []int) (any, error) {
			switch op {
			case "insert":
				return tree.Insert(args[0]), nil
			case "contains":
				return tree.Contains(args[0]), nil
			case "remove":
				return tree.Remove(args[0]), nil
			case "min":
				return tree.Min()
			case "max":
				return tree.Max()
			case "height":
				return tree.Height(), nil
			case "size":
				return tree.Size(), nil
			case "inorder":
				return tree.InOrder(), nil
			case "preorder":
				return tree.PreOrder(), nil
			}
			return nil, unknown(op)
		}
	})
}
