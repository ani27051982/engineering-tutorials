// Runnable examples for the balancedtree package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package balancedtree_test

import (
	"fmt"

	"tutorials/dsa/datastructures/balancedtree"
)

// Example inserts sorted input, the worst case for a plain BST: both trees
// stay logarithmically shallow.
func Example() {
	avl := balancedtree.NewAVL()
	rb := balancedtree.NewRedBlack()
	for v := 1; v <= 7; v++ {
		avl.Insert(v)
		rb.Insert(v)
	}
	fmt.Println(avl.PreOrder(), avl.Height(), avl.Validate())
	fmt.Println(rb.PreOrderColors(), rb.Height(), rb.BlackHeight(), rb.Validate())

	avl.Remove(4)
	fmt.Println(avl.InOrder())
	// Output:
	// [4 2 1 3 6 5 7] 3 true
	// [{2 B} {1 B} {4 R} {3 B} {6 B} {5 R} {7 R}] 4 2 true
	// [1 2 3 5 6 7]
}
