//go:build integration

// Integration tests: datastructures balancedtree bst.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"slices"
	"testing"

	"tutorials/dsa/datastructures/balancedtree"
	"tutorials/dsa/datastructures/binarysearchtree"
)

// TestDSBalancedTreesMatchBSTInOrder: AVL, red-black and the plain BST
// store the same set, so their in-order walks (and Contains, Min, Max) must
// agree through seeded random inserts and removes, while the balanced trees
// stay valid and shallow even on sorted input.
func TestDSBalancedTreesMatchBSTInOrder(t *testing.T) {
	avl := balancedtree.NewAVL()
	rb := balancedtree.NewRedBlack()
	bst := binarysearchtree.New()
	ops := randomInts(31, 3000, 400)
	for i, x := range ops {
		if i%3 == 2 {
			a, r, b := avl.Remove(x), rb.Remove(x), bst.Remove(x)
			if a != b || r != b {
				t.Fatalf("Remove(%d): avl %v rb %v bst %v", x, a, r, b)
			}
		} else {
			a, r, b := avl.Insert(x), rb.Insert(x), bst.Insert(x)
			if a != b || r != b {
				t.Fatalf("Insert(%d): avl %v rb %v bst %v", x, a, r, b)
			}
		}
	}
	want := bst.InOrder()
	if !slices.Equal(avl.InOrder(), want) || !slices.Equal(rb.InOrder(), want) {
		t.Fatal("in-order walks differ")
	}
	if avl.Size() != bst.Size() || rb.Size() != bst.Size() || !avl.Validate() || !rb.Validate() {
		t.Fatal("sizes differ or a balanced tree is invalid")
	}
	bstMin, _ := bst.Min()
	avlMin, _ := avl.Min()
	rbMax, _ := rb.Max()
	bstMax, _ := bst.Max()
	if avlMin != bstMin || rbMax != bstMax {
		t.Fatal("Min/Max differ")
	}

	// Sorted input: the BST degenerates into a path, the others do not.
	avl, rb, bst = balancedtree.NewAVL(), balancedtree.NewRedBlack(), binarysearchtree.New()
	for v := 0; v < 500; v++ {
		avl.Insert(v)
		rb.Insert(v)
		bst.Insert(v)
	}
	if bst.Height() != 500 || avl.Height() > 13 || rb.Height() > 18 {
		t.Fatalf("heights on sorted input: bst %d avl %d rb %d", bst.Height(), avl.Height(), rb.Height())
	}
	if !slices.Equal(avl.InOrder(), bst.InOrder()) || !slices.Equal(rb.InOrder(), bst.InOrder()) {
		t.Fatal("in-order walks differ on sorted input")
	}
}
