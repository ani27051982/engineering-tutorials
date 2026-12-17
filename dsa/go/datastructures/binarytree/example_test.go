// Runnable examples for the binarytree package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package binarytree_test

import (
	"fmt"

	"tutorials/dsa/datastructures/binarytree"
)

// Example builds this tree from [1, 2, 3, null, 4] and walks it:
//
//	  1
//	2   3
//	 4
func Example() {
	v := binarytree.Val
	tree, err := binarytree.FromLevelOrder([]*int{v(1), v(2), v(3), nil, v(4)})
	if err != nil {
		panic(err)
	}
	fmt.Println(tree.PreOrder(), tree.InOrder(), tree.PostOrderIterative())
	fmt.Println(tree.LevelOrder(), tree.Height())
	lca, _ := tree.LCA(4, 3)
	fmt.Println(lca)
	// Output:
	// [1 2 4 3] [2 4 1 3] [4 2 3 1]
	// [[1] [2 3] [4]] 3
	// 1
}
