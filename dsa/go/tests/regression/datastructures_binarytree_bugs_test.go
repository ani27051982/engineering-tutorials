//go:build regression

// Regression tests: datastructures binarytree bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/datastructures/binarytree"
)

// Named bug regressions for the plain binary tree.

// DSLevelOrder turns ints into a level-order list, with DSNull for null.
func DSLevelOrder(values ...int) []*int {
	out := make([]*int, len(values))
	for i, v := range values {
		if v != DSNull {
			out[i] = binarytree.Val(v)
		}
	}
	return out
}

// DSNull marks a null entry in DSLevelOrder.
const DSNull = -1 << 62

// Bug (binary_tree_null_nodes_do_not_take_children): the builder handed
// children to null positions too, so in [1, null, 2, 3] the 3 went under the
// missing left child instead of under 2.
func TestDSBinaryTreeNullNodesDoNotTakeChildren(t *testing.T) {
	tree, err := binarytree.FromLevelOrder(DSLevelOrder(1, DSNull, 2, 3))
	if err != nil {
		t.Fatal(err)
	}
	if got := tree.LevelOrder(); len(got) != 3 || !slices.Equal(got[2], []int{3}) {
		t.Fatalf("LevelOrder = %v, want [[1] [2] [3]]", got)
	}
	if got := tree.InOrder(); !slices.Equal(got, []int{1, 3, 2}) {
		t.Fatalf("InOrder = %v, want [1 3 2] (3 is 2's left child)", got)
	}
}

// Bug (postorder_iterative_visits_right_subtree_before_parent): emitting a
// node as soon as its left subtree is done puts it before its right subtree.
func TestDSBinaryTreePostorderIterativeVisitsRightSubtreeBeforeParent(t *testing.T) {
	tree, _ := binarytree.FromLevelOrder(DSLevelOrder(1, 2, 3, 4, 5, DSNull, 6, DSNull, DSNull, 7))
	want := tree.PostOrder()
	if got := tree.PostOrderIterative(); !slices.Equal(got, want) {
		t.Fatalf("PostOrderIterative = %v, PostOrder = %v", got, want)
	}
	if !slices.Equal(want, []int{4, 7, 5, 2, 6, 3, 1}) {
		t.Fatalf("PostOrder = %v, want [4 7 5 2 6 3 1]", want)
	}
}

// Bug (lca_missing_value_is_error_not_the_other_node): the textbook one-pass
// LCA returns whichever value it found, so LCA(present, missing) answered
// with the present node instead of failing.
func TestDSBinaryTreeLCAMissingValueIsErrorNotTheOtherNode(t *testing.T) {
	tree, _ := binarytree.FromLevelOrder(DSLevelOrder(3, 5, 1, 6, 2, 0, 8))
	if v, err := tree.LCA(5, 42); !errors.Is(err, binarytree.ErrValueNotFound) {
		t.Fatalf("LCA(5, 42) = %d, %v; want ErrValueNotFound", v, err)
	}
	if v, err := tree.LCA(42, 42); !errors.Is(err, binarytree.ErrValueNotFound) {
		t.Fatalf("LCA(42, 42) = %d, %v; want ErrValueNotFound", v, err)
	}
	if v, err := tree.LCA(6, 2); v != 5 || err != nil {
		t.Fatalf("LCA(6, 2) = %d, %v; want 5", v, err)
	}
}
