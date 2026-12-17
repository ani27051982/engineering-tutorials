//go:build regression

// Regression tests: datastructures balancedtree fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/dsa/datastructures/balancedtree"
)

// TestDSFixtureBalancedTreeAVL replays datastructures/balancedtree.json key
// "avl". preorder pins down the exact shape, validate the invariants.
func TestDSFixtureBalancedTreeAVL(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/balancedtree.json", "avl", func(DSArgs) (DSDispatcher, error) {
		tree := balancedtree.NewAVL()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "insert":
				return tree.Insert(a.Int(0)), nil
			case "remove":
				return tree.Remove(a.Int(0)), nil
			case "contains":
				return tree.Contains(a.Int(0)), nil
			case "size":
				return tree.Size(), nil
			case "height":
				return tree.Height(), nil
			case "min":
				return tree.Min()
			case "max":
				return tree.Max()
			case "inorder":
				return tree.InOrder(), nil
			case "preorder":
				return tree.PreOrder(), nil
			case "validate":
				return tree.Validate(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}

// TestDSFixtureBalancedTreeRedBlack replays datastructures/balancedtree.json
// key "redblack". preorder_colors pins down shape AND colours (CLRS).
func TestDSFixtureBalancedTreeRedBlack(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/balancedtree.json", "redblack", func(DSArgs) (DSDispatcher, error) {
		tree := balancedtree.NewRedBlack()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "insert":
				return tree.Insert(a.Int(0)), nil
			case "remove":
				return tree.Remove(a.Int(0)), nil
			case "contains":
				return tree.Contains(a.Int(0)), nil
			case "size":
				return tree.Size(), nil
			case "height":
				return tree.Height(), nil
			case "black_height":
				return tree.BlackHeight(), nil
			case "min":
				return tree.Min()
			case "max":
				return tree.Max()
			case "inorder":
				return tree.InOrder(), nil
			case "preorder_colors":
				out := [][]any{}
				for _, cv := range tree.PreOrderColors() {
					out = append(out, []any{cv.Value, cv.Color.String()})
				}
				return out, nil
			case "validate":
				return tree.Validate(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}
