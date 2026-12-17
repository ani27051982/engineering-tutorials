//go:build regression

// Regression tests: datastructures balancedtree bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"math"
	"slices"
	"testing"

	"tutorials/dsa/datastructures/balancedtree"
)

// Named bug regressions for the AVL and red-black trees.

// Bug (avl_remove_with_balanced_child_uses_single_rotation): after a removal
// the taller child can be perfectly balanced; treating balance 0 like the
// "inner" case and double-rotating leaves the tree unbalanced.
func TestDSAVLRemoveWithBalancedChildUsesSingleRotation(t *testing.T) {
	tree := balancedtree.NewAVL()
	for _, v := range []int{2, 1, 4, 3, 5} {
		tree.Insert(v)
	}
	tree.Remove(1)
	if got := tree.PreOrder(); !slices.Equal(got, []int{4, 2, 3, 5}) || !tree.Validate() {
		t.Fatalf("PreOrder = %v (valid %v), want [4 2 3 5]", got, tree.Validate())
	}
}

// Bug (avl_height_updated_after_rotation_bottom_up): a rotation must update
// the node that moved DOWN before the one that moved up; the other order
// computes the new root's height from a stale child height.
func TestDSAVLHeightUpdatedAfterRotationBottomUp(t *testing.T) {
	tree := balancedtree.NewAVL()
	for v := 1; v <= 1000; v++ { // ascending input: a rotation at almost every step
		tree.Insert(v)
		if !tree.Validate() {
			t.Fatalf("invalid after inserting %d", v)
		}
	}
	bound := 1.4405*math.Log2(float64(tree.Size())+2) - 0.3277
	if h := float64(tree.Height()); h >= bound || tree.Height() != 10 {
		t.Fatalf("Height = %v, want 10 (< %.2f)", h, bound)
	}
}

// DSColors renders PreOrderColors compactly for comparisons.
func DSColors(tree *balancedtree.RedBlackTree) []string {
	out := []string{}
	for _, cv := range tree.PreOrderColors() {
		out = append(out, fmt.Sprintf("%v%d", cv.Color, cv.Value))
	}
	return out
}

// Bug (rb_delete_fixup_handles_nil_x_with_parent): deleting a black leaf
// leaves x = the nil leaf; with a real nil pointer (no sentinel, or a
// transplant that skips the parent assignment) the fix-up cannot reach x's
// parent and sibling.
func TestDSRedBlackDeleteFixupHandlesNilXWithParent(t *testing.T) {
	tree := balancedtree.NewRedBlack()
	for _, v := range []int{10, 5, 15, 1} { // 10B (5B (1R) 15B)
		tree.Insert(v)
	}
	tree.Remove(15) // black leaf: x is the sentinel under 10
	want := []balancedtree.ColoredValue{{Value: 5, Color: balancedtree.Black}, {Value: 1, Color: balancedtree.Black}, {Value: 10, Color: balancedtree.Black}}
	if got := tree.PreOrderColors(); !slices.Equal(got, want) || !tree.Validate() {
		t.Fatalf("PreOrderColors = %v (valid %v), want %v", got, tree.Validate(), want)
	}
}

// Bug (rb_root_is_recoloured_black_after_insert_fixup): insert case 1 can
// push red all the way up to the root; the final "root = black" restores
// property 2.
func TestDSRedBlackRootIsRecolouredBlackAfterInsertFixup(t *testing.T) {
	tree := balancedtree.NewRedBlack()
	for _, v := range []int{10, 5, 15, 1} { // inserting 1 recolours 10 red (case 1)
		tree.Insert(v)
	}
	if got := DSColors(tree); !slices.Equal(got, []string{"B10", "B5", "R1", "B15"}) || !tree.Validate() {
		t.Fatalf("colours = %v (valid %v), want [B10 B5 R1 B15]", got, tree.Validate())
	}
	if tree.BlackHeight() != 2 {
		t.Fatalf("BlackHeight = %d, want 2", tree.BlackHeight())
	}
}
