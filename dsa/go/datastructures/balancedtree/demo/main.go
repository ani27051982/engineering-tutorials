// Command demo walks through the balanced tree lesson: an AVL tree and a
// red-black tree fed the sorted input that ruins a plain BST, their heights,
// removals, the invariant checks and the empty-tree error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/balancedtree/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/balancedtree"
)

func main() {
	fmt.Println("== AVL tree ==")
	a := balancedtree.NewAVL()
	// Sorted inserts trigger rotations that keep the height logarithmic.
	for i := 1; i <= 7; i++ {
		a.Insert(i)
	}
	fmt.Printf("insert 1..7 in order -> height %d (a plain BST would be 7)\n", a.Height())
	fmt.Printf("preOrder -> %v, inOrder -> %v\n", a.PreOrder(), a.InOrder())
	fmt.Printf("insert(4) again -> %v, contains(5) -> %v\n", a.Insert(4), a.Contains(5))
	fmt.Printf("remove(4) -> %v, preOrder %v, valid %v\n", a.Remove(4), a.PreOrder(), a.Validate())
	lo, _ := a.Min()
	hi, _ := a.Max()
	fmt.Printf("min -> %d, max -> %d, size %d\n", lo, hi, a.Size())
	if _, err := balancedtree.NewAVL().Min(); err != nil {
		fmt.Printf("min of empty AVL tree -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== Red-black tree ==")
	r := balancedtree.NewRedBlack()
	for i := 1; i <= 7; i++ {
		r.Insert(i)
	}
	fmt.Printf("insert 1..7 in order -> height %d, black height %d\n", r.Height(), r.BlackHeight())
	fmt.Printf("preOrder with colours -> %v\n", r.PreOrderColors())
	// Recolouring and rotations restore the rules after a delete.
	fmt.Printf("remove(2) -> %v, inOrder %v, valid %v\n", r.Remove(2), r.InOrder(), r.Validate())
	fmt.Printf("remove(42) missing -> %v\n", r.Remove(42))
	if _, err := balancedtree.NewRedBlack().Max(); err != nil {
		fmt.Printf("max of empty red-black tree -> error: %v\n", err)
	}
}
