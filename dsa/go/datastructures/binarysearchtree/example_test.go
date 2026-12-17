// Runnable examples for the binarysearchtree package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package binarysearchtree_test

import (
	"fmt"

	"tutorials/dsa/datastructures/binarysearchtree"
)

// Example shows that an in-order walk of a BST yields sorted values.
func Example() {
	t := binarysearchtree.New()
	for _, v := range []int{8, 3, 10, 1, 6, 14} {
		t.Insert(v)
	}
	fmt.Println(t.InOrder(), t.Height())

	t.Remove(8) // root with two children: replaced by its successor, 10
	fmt.Println(t.PreOrder())
	// Output:
	// [1 3 6 8 10 14] 3
	// [10 3 1 6 14]
}
