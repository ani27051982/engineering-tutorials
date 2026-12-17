// Package binarysearchtree implements an unbalanced binary search tree (BST)
// of ints.
//
// "Unbalanced" means nothing rebalances the tree: inserting sorted values
// builds a chain whose height equals its size, and every operation then
// costs O(n). Self-balancing variants (AVL, red-black) keep the height at
// O(log n); this tutorial keeps the plain version so the shape is easy to
// follow.
//
// Author: Animesh Kumar Dubey
package binarysearchtree

import "errors"

// ErrEmpty is returned by Min and Max on an empty tree.
var ErrEmpty = errors.New("tree is empty")

// node is one tree node. A nil *node is an empty subtree.
type node struct {
	value       int
	left, right *node
}

// Tree is an unbalanced BST that rejects duplicates.
//
// BST invariant: for every node, all values in its left subtree are smaller
// and all values in its right subtree are larger. Every method below relies
// on it to discard half of a subtree at each step.
//
// The zero value is an empty tree ready to use.
type Tree struct {
	root *node
	size int
}

// New returns an empty tree. It is equivalent to &Tree{}.
func New() *Tree { return &Tree{} }

// Insert adds x and reports true, or reports false if x is already present.
//
// Complexity: O(h), where h is the height (O(log n) balanced, O(n) worst).
func (t *Tree) Insert(x int) bool {
	// link points at the pointer that must change (root or a child field),
	// which removes the special case for an empty tree.
	link := &t.root
	for *link != nil {
		switch n := *link; {
		case x < n.value:
			link = &n.left
		case x > n.value:
			link = &n.right
		default:
			return false // duplicate
		}
	}
	*link = &node{value: x}
	t.size++
	return true
}

// Contains reports whether x is in the tree.
//
// Complexity: O(h).
func (t *Tree) Contains(x int) bool {
	n := t.root
	for n != nil {
		switch {
		case x < n.value:
			n = n.left
		case x > n.value:
			n = n.right
		default:
			return true
		}
	}
	return false
}

// Remove deletes x and reports whether it was present.
//
// The three cases:
//   - leaf: just unlink it;
//   - one child: the child takes the node's place;
//   - two children: copy the in-order SUCCESSOR (smallest value of the right
//     subtree) into the node, then delete the successor from the right
//     subtree. The successor has no left child, so that second delete is
//     always one of the easy cases.
//
// Complexity: O(h).
func (t *Tree) Remove(x int) bool {
	var removed bool
	t.root, removed = remove(t.root, x)
	if removed {
		t.size--
	}
	return removed
}

// remove deletes x from the subtree rooted at n and returns the new subtree
// root together with whether x was found.
func remove(n *node, x int) (*node, bool) {
	if n == nil {
		return nil, false
	}
	var ok bool
	switch {
	case x < n.value:
		n.left, ok = remove(n.left, x)
		return n, ok
	case x > n.value:
		n.right, ok = remove(n.right, x)
		return n, ok
	}
	if n.left == nil {
		return n.right, true
	}
	if n.right == nil {
		return n.left, true
	}
	succ := n.right
	for succ.left != nil {
		succ = succ.left
	}
	n.value = succ.value
	n.right, _ = remove(n.right, succ.value)
	return n, true
}

// Min returns the smallest value, or ErrEmpty.
//
// Complexity: O(h): follow left children.
func (t *Tree) Min() (int, error) {
	if t.root == nil {
		return 0, ErrEmpty
	}
	n := t.root
	for n.left != nil {
		n = n.left
	}
	return n.value, nil
}

// Max returns the largest value, or ErrEmpty.
//
// Complexity: O(h): follow right children.
func (t *Tree) Max() (int, error) {
	if t.root == nil {
		return 0, ErrEmpty
	}
	n := t.root
	for n.right != nil {
		n = n.right
	}
	return n.value, nil
}

// Height returns the number of nodes on the longest root-to-leaf path.
// An empty tree has height 0 and a single node has height 1.
//
// Complexity: O(n): every node is visited.
func (t *Tree) Height() int { return height(t.root) }

func height(n *node) int {
	if n == nil {
		return 0
	}
	return 1 + max(height(n.left), height(n.right))
}

// Size returns the number of values in the tree.
//
// Complexity: O(1).
func (t *Tree) Size() int { return t.size }

// InOrder returns the values left-root-right, which for a BST is ascending
// order. The result is never nil.
//
// Complexity: O(n).
func (t *Tree) InOrder() []int {
	out := make([]int, 0, t.size)
	var walk func(*node)
	walk = func(n *node) {
		if n == nil {
			return
		}
		walk(n.left)
		out = append(out, n.value)
		walk(n.right)
	}
	walk(t.root)
	return out
}

// PreOrder returns the values root-left-right. Inserting them in this order
// into an empty tree rebuilds the same shape, which makes it handy for tests.
// The result is never nil.
//
// Complexity: O(n).
func (t *Tree) PreOrder() []int {
	out := make([]int, 0, t.size)
	var walk func(*node)
	walk = func(n *node) {
		if n == nil {
			return
		}
		out = append(out, n.value)
		walk(n.left)
		walk(n.right)
	}
	walk(t.root)
	return out
}
