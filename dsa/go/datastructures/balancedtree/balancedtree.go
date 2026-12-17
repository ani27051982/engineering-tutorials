// Package balancedtree implements two self-balancing binary search trees of
// distinct ints:
//
//   - AVLTree (avl_tree.go): every node stores its height and the two
//     subtree heights differ by at most 1; rotations restore that after
//     each insert and remove. Height < 1.4405*log2(n+2).
//   - RedBlackTree (red_black_tree.go): the classic CLRS red-black tree with
//     a sentinel nil node; colours and rotations keep every root-to-leaf
//     path within a factor 2 of the others. Height <= 2*log2(n+1).
//
// Both guarantee O(log n) insert, remove and lookup, unlike the unbalanced
// datastructures/binarysearchtree, which degrades to a linked list (O(n))
// on sorted input. Both follow fixed rules (documented on each method), so
// the shape after a given sequence of operations is deterministic; the
// shared fixtures compare it exactly.
//
// Author: Animesh Kumar Dubey
package balancedtree

import "errors"

// ErrEmpty is returned by Min and Max on an empty tree.
var ErrEmpty = errors.New("tree is empty")
