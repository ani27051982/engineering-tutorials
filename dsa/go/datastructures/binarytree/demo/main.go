// Command demo walks through the binary tree lesson: building a tree from a
// level-order list with gaps, recursive and iterative traversals, level
// order, lowest common ancestor, mirroring, and the invalid-input errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/binarytree/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strconv"
	"strings"

	"tutorials/dsa/datastructures/binarytree"
)

func main() {
	fmt.Println("== Binary tree ==")
	// nil marks a missing child: 2 has no right child here.
	v := binarytree.Val
	input := []*int{v(1), v(2), v(3), v(4), nil, v(5), v(6)}
	t, err := binarytree.FromLevelOrder(input)
	if err != nil {
		panic(err)
	}
	fmt.Printf("fromLevelOrder %s -> size %d, height %d\n", show(input), t.Size(), t.Height())
	fmt.Printf("preOrder -> %v, inOrder -> %v, postOrder -> %v\n", t.PreOrder(), t.InOrder(), t.PostOrder())
	// The iterative versions use an explicit stack and must agree.
	fmt.Printf("iterative pre/in/post -> %v %v %v\n", t.PreOrderIterative(), t.InOrderIterative(), t.PostOrderIterative())
	fmt.Printf("levelOrder -> %v\n", t.LevelOrder())
	lca, _ := t.LCA(4, 2)
	lca2, _ := t.LCA(4, 6)
	fmt.Printf("lca(4, 2) -> %d, lca(4, 6) -> %d\n", lca, lca2)
	t.Mirror()
	fmt.Printf("mirror -> levelOrder %v, toLevelOrder %s\n", t.LevelOrder(), show(t.ToLevelOrder()))

	empty, _ := binarytree.FromLevelOrder(nil)
	fmt.Printf("fromLevelOrder [] -> size %d, levelOrder %v\n", empty.Size(), empty.LevelOrder())

	if _, err := t.LCA(4, 42); err != nil {
		fmt.Printf("lca(4, 42) -> error: %v\n", err)
	}
	// A child under a missing parent cannot be placed.
	if _, err := binarytree.FromLevelOrder([]*int{nil, v(1)}); err != nil {
		fmt.Printf("fromLevelOrder [null 1] -> error: %v\n", err)
	}
}

// show prints a level-order list with null for the gaps.
func show(xs []*int) string {
	parts := make([]string, len(xs))
	for i, x := range xs {
		if x == nil {
			parts[i] = "null"
		} else {
			parts[i] = strconv.Itoa(*x)
		}
	}
	return "[" + strings.Join(parts, " ") + "]"
}
