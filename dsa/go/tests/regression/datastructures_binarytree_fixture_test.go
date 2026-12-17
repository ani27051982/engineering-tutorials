//go:build regression

// Regression tests: datastructures binarytree fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"testing"

	"tutorials/dsa/datastructures/binarytree"
)

// TestDSFixtureBinaryTreeCases replays datastructures/binarytree.json key
// "cases"; each case's single constructor argument is the level-order list.
func TestDSFixtureBinaryTreeCases(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/binarytree.json", "cases", func(args DSArgs) (DSDispatcher, error) {
		tree, err := binarytree.FromLevelOrder(args.OptInts(0))
		if err != nil {
			return nil, err
		}
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "size":
				return tree.Size(), nil
			case "height":
				return tree.Height(), nil
			case "preorder":
				return tree.PreOrder(), nil
			case "inorder":
				return tree.InOrder(), nil
			case "postorder":
				return tree.PostOrder(), nil
			case "preorder_iterative":
				return tree.PreOrderIterative(), nil
			case "inorder_iterative":
				return tree.InOrderIterative(), nil
			case "postorder_iterative":
				return tree.PostOrderIterative(), nil
			case "level_order":
				return tree.LevelOrder(), nil
			case "to_level_order":
				return tree.ToLevelOrder(), nil
			case "mirror":
				return DSNoValue(tree.Mirror)
			case "lca":
				return tree.LCA(a.Int(0), a.Int(1))
			}
			return nil, unknown(op)
		}, nil
	})
}

// TestDSFixtureBinaryTreeFromLevelOrder replays key "from_level_order":
// expected is ToLevelOrder() of the built tree, or "error".
func TestDSFixtureBinaryTreeFromLevelOrder(t *testing.T) {
	var cases []struct {
		LevelOrder []*int `json:"level_order"`
		Expected   any    `json:"expected"`
	}
	DSLoadKey(t, "datastructures/binarytree.json", "from_level_order", &cases)
	for i, c := range cases {
		t.Run(fmt.Sprint(i), func(t *testing.T) {
			input := c.LevelOrder
			if input == nil {
				input = []*int{}
			}
			tree, err := binarytree.FromLevelOrder(input)
			var got any
			if err == nil {
				got = tree.ToLevelOrder()
			}
			DSCheckResult(t, fmt.Sprintf("from_level_order %d", i), got, err, c.Expected)
		})
	}
}
