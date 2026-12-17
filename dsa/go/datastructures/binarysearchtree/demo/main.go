// Command demo walks through the binary search tree lesson: inserts that keep
// smaller keys on the left, traversals, removing nodes with zero, one and two
// children, the degenerate tree from sorted input, and the empty-tree error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/binarysearchtree/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/binarysearchtree"
)

func main() {
	fmt.Println("== Binary search tree ==")
	t := binarysearchtree.New()
	for _, x := range []int{50, 30, 70, 20, 40, 60, 80} {
		t.Insert(x)
	}
	fmt.Printf("insert 50, 30, 70, 20, 40, 60, 80 -> size %d, height %d\n", t.Size(), t.Height())
	// In-order visits left, node, right, so a BST comes out sorted.
	fmt.Printf("inOrder -> %v\n", t.InOrder())
	fmt.Printf("preOrder -> %v\n", t.PreOrder())
	fmt.Printf("insert(40) again -> %v (duplicates are rejected)\n", t.Insert(40))
	lo, _ := t.Min()
	hi, _ := t.Max()
	fmt.Printf("contains(60) -> %v, min -> %d, max -> %d\n", t.Contains(60), lo, hi)

	fmt.Printf("remove(20) leaf -> %v, inOrder %v\n", t.Remove(20), t.InOrder())
	t.Insert(65)
	fmt.Printf("insert 65; remove(60) one child -> %v, preOrder %v\n", t.Remove(60), t.PreOrder())
	// A node with two children is replaced by its in-order successor.
	fmt.Printf("remove(50) two children -> %v, preOrder %v\n", t.Remove(50), t.PreOrder())

	// Edge case: sorted inserts build a linked list, height == size.
	s := binarysearchtree.New()
	for i := 1; i <= 5; i++ {
		s.Insert(i)
	}
	fmt.Printf("insert 1..5 in order -> height %d (degenerate)\n", s.Height())

	if _, err := binarysearchtree.New().Min(); err != nil {
		fmt.Printf("min of empty tree -> error: %v\n", err)
	}
}
