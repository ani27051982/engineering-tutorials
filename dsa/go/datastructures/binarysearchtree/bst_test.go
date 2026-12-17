// Unit tests for bst.go in the binarysearchtree package.
//
// Author: Animesh Kumar Dubey

package binarysearchtree

import (
	"errors"
	"slices"
	"testing"
)

// build returns a tree with the values inserted in the given order.
func build(values ...int) *Tree {
	t := New()
	for _, v := range values {
		t.Insert(v)
	}
	return t
}

// sample is the tree used by several tests:
//
//	      50
//	    /    \
//	  30      70
//	 /  \    /  \
//	20  40  60  80
//	          \
//	          65
func sample() *Tree { return build(50, 30, 70, 20, 40, 60, 80, 65) }

func TestEmptyTree(t *testing.T) {
	tr := New()
	if tr.Size() != 0 || tr.Height() != 0 || tr.Contains(1) || tr.Remove(1) {
		t.Fatal("empty tree reported content")
	}
	if _, err := tr.Min(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Min: %v", err)
	}
	if _, err := tr.Max(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Max: %v", err)
	}
	if got := tr.InOrder(); got == nil || len(got) != 0 {
		t.Errorf("InOrder = %#v", got)
	}
}

func TestInsertRejectsDuplicates(t *testing.T) {
	tr := sample()
	if tr.Insert(40) {
		t.Fatal("duplicate insert returned true")
	}
	if tr.Size() != 8 {
		t.Fatalf("Size = %d", tr.Size())
	}
}

func TestTraversalsMinMaxHeight(t *testing.T) {
	tr := sample()
	if got := tr.InOrder(); !slices.Equal(got, []int{20, 30, 40, 50, 60, 65, 70, 80}) {
		t.Errorf("InOrder = %v", got)
	}
	if got := tr.PreOrder(); !slices.Equal(got, []int{50, 30, 20, 40, 70, 60, 65, 80}) {
		t.Errorf("PreOrder = %v", got)
	}
	lo, _ := tr.Min()
	hi, _ := tr.Max()
	if lo != 20 || hi != 80 || tr.Height() != 4 {
		t.Errorf("Min %d Max %d Height %d", lo, hi, tr.Height())
	}
	if !tr.Contains(65) || tr.Contains(66) {
		t.Error("Contains is wrong")
	}
}

func TestRemoveLeafOneChildTwoChildren(t *testing.T) {
	tr := sample()
	if !tr.Remove(20) { // leaf
		t.Fatal("Remove(20)")
	}
	if !tr.Remove(60) { // one child (65)
		t.Fatal("Remove(60)")
	}
	if got := tr.PreOrder(); !slices.Equal(got, []int{50, 30, 40, 70, 65, 80}) {
		t.Fatalf("after leaf/one-child removal PreOrder = %v", got)
	}
	if !tr.Remove(50) { // root with two children: successor 65 moves up
		t.Fatal("Remove(50)")
	}
	if got := tr.PreOrder(); !slices.Equal(got, []int{65, 30, 40, 70, 80}) {
		t.Fatalf("after root removal PreOrder = %v", got)
	}
	if tr.Remove(50) {
		t.Fatal("removing a missing value returned true")
	}
	if tr.Size() != 5 {
		t.Fatalf("Size = %d", tr.Size())
	}
}

func TestSortedInsertsDegenerate(t *testing.T) {
	tr := build(1, 2, 3, 4, 5, 6)
	if tr.Height() != 6 {
		t.Fatalf("Height = %d; sorted input should give a chain", tr.Height())
	}
}

func TestRemoveEverything(t *testing.T) {
	tr := sample()
	for _, v := range []int{50, 70, 30, 65, 20, 80, 40, 60} {
		if !tr.Remove(v) {
			t.Fatalf("Remove(%d) = false", v)
		}
	}
	if tr.Size() != 0 || tr.root != nil {
		t.Fatal("tree not empty after removing every value")
	}
}
