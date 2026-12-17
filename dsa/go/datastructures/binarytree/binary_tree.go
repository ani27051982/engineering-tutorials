// Package binarytree implements a plain (unordered) binary tree of ints,
// built from a LeetCode-style level-order list with nulls, with the classic
// traversals (recursive and iterative), height, size, mirror and lowest
// common ancestor.
//
// Unlike datastructures/binarysearchtree, values here are in no particular
// order: the SHAPE is the data. That is why the constructor takes a
// level-order description of the shape and ToLevelOrder gives it back.
//
// Author: Animesh Kumar Dubey
package binarytree

import (
	"errors"
	"fmt"

	"tutorials/dsa/datastructures/queue"
	"tutorials/dsa/datastructures/stack"
)

// ErrInvalidLevelOrder is returned by FromLevelOrder when a non-null entry
// would have no parent ([1, null, null, 5] or [null, 1]).
var ErrInvalidLevelOrder = errors.New("invalid level-order list")

// ErrValueNotFound is returned by LCA when a value is not in the tree. It is
// wrapped with the value, so compare with errors.Is.
var ErrValueNotFound = errors.New("value not in tree")

// node is one tree node; nil children mean "no child".
type node struct {
	value       int
	left, right *node
}

// Tree is a binary tree of ints. The zero value is an empty tree.
type Tree struct {
	root *node
}

// Val returns a pointer to v, for writing level-order lists by hand:
// []*int{binarytree.Val(1), nil, binarytree.Val(2)}.
func Val(v int) *int { return &v }

// FromLevelOrder builds a tree from a level-order list in which nil means
// "no node" (LeetCode style). Step by step:
//
//  1. Entry 0 is the root. An empty list or a nil root is the empty tree.
//  2. The created nodes are taken in FIFO order (a queue); each one takes the
//     next two entries as its left and right child, nil meaning no child.
//     A nil entry creates no node, so it never takes children itself: in
//     [1, null, 2, 3] the 3 belongs to 2, not to the missing left child.
//  3. Missing trailing entries count as nil.
//  4. Entries left over once no node is waiting for children must all be
//     nil; a value there would have no parent, so the list is rejected with
//     ErrInvalidLevelOrder.
//
// Complexity: O(n) time and O(w) extra space, w the widest level.
func FromLevelOrder(values []*int) (*Tree, error) {
	if len(values) == 0 || values[0] == nil {
		if err := allNil(values); err != nil {
			return nil, err
		}
		return &Tree{}, nil
	}
	root := &node{value: *values[0]}
	waiting := queue.New[*node]() // nodes that still have to take children
	waiting.Enqueue(root)
	i := 1
	for !waiting.IsEmpty() && i < len(values) {
		parent, _ := waiting.Dequeue()
		for _, child := range []**node{&parent.left, &parent.right} {
			if i < len(values) && values[i] != nil {
				*child = &node{value: *values[i]}
				waiting.Enqueue(*child)
			}
			i++
		}
	}
	if i < len(values) {
		if err := allNil(values[i:]); err != nil {
			return nil, err
		}
	}
	return &Tree{root: root}, nil
}

// allNil returns ErrInvalidLevelOrder if some entry of rest is non-nil.
func allNil(rest []*int) error {
	for _, v := range rest {
		if v != nil {
			return fmt.Errorf("%w: value %d has no parent", ErrInvalidLevelOrder, *v)
		}
	}
	return nil
}

// Size returns the number of nodes.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) Size() int { return size(t.root) }

func size(n *node) int {
	if n == nil {
		return 0
	}
	return 1 + size(n.left) + size(n.right)
}

// Height returns the number of NODES on the longest root-to-leaf path: 0 for
// the empty tree, 1 for a single node (the same convention as the BST
// lesson; some books count edges instead and get one less).
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) Height() int { return height(t.root) }

func height(n *node) int {
	if n == nil {
		return 0
	}
	return 1 + max(height(n.left), height(n.right))
}

// PreOrder returns the values in preorder (node, left, right), recursively.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) PreOrder() []int {
	out := []int{}
	var walk func(*node)
	walk = func(n *node) {
		if n != nil {
			out = append(out, n.value)
			walk(n.left)
			walk(n.right)
		}
	}
	walk(t.root)
	return out
}

// InOrder returns the values in in-order (left, node, right), recursively.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) InOrder() []int {
	out := []int{}
	var walk func(*node)
	walk = func(n *node) {
		if n != nil {
			walk(n.left)
			out = append(out, n.value)
			walk(n.right)
		}
	}
	walk(t.root)
	return out
}

// PostOrder returns the values in postorder (left, right, node), recursively.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) PostOrder() []int {
	out := []int{}
	var walk func(*node)
	walk = func(n *node) {
		if n != nil {
			walk(n.left)
			walk(n.right)
			out = append(out, n.value)
		}
	}
	walk(t.root)
	return out
}

// PreOrderIterative returns the same as PreOrder using an explicit stack
// (the tutorial stack from datastructures/stack) instead of recursion. The
// RIGHT child is pushed first so that the left child is popped, and
// visited, first.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) PreOrderIterative() []int {
	out := []int{}
	if t.root == nil {
		return out
	}
	s := stack.New[*node]()
	s.Push(t.root)
	for !s.IsEmpty() {
		n, _ := s.Pop()
		out = append(out, n.value)
		if n.right != nil {
			s.Push(n.right)
		}
		if n.left != nil {
			s.Push(n.left)
		}
	}
	return out
}

// InOrderIterative returns the same as InOrder using an explicit stack: go
// as far left as possible remembering the path, visit the top of the stack,
// then continue with its right subtree.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) InOrderIterative() []int {
	out := []int{}
	s := stack.New[*node]()
	for n := t.root; n != nil || !s.IsEmpty(); {
		for ; n != nil; n = n.left {
			s.Push(n)
		}
		n, _ = s.Pop()
		out = append(out, n.value)
		n = n.right
	}
	return out
}

// PostOrderIterative returns the same as PostOrder using ONE explicit stack
// and a "last visited" pointer. A node on top of the stack is emitted only
// once its right subtree is finished: either it has no right child, or the
// right child is the node we emitted last. Emitting it as soon as its LEFT
// subtree is done (the common bug) puts the parent before its right subtree.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) PostOrderIterative() []int {
	out := []int{}
	s := stack.New[*node]()
	var last *node
	for n := t.root; n != nil || !s.IsEmpty(); {
		if n != nil {
			s.Push(n)
			n = n.left
			continue
		}
		top, _ := s.Peek()
		if top.right != nil && top.right != last {
			n = top.right // visit the right subtree first
		} else {
			out = append(out, top.value)
			last, _ = s.Pop()
		}
	}
	return out
}

// LevelOrder returns the values level by level, top down, each level left
// to right: [[1] [2 3] [4]]. The empty tree gives an empty slice.
//
// Complexity: O(n) time, O(w) space for the current level.
func (t *Tree) LevelOrder() [][]int {
	levels := [][]int{}
	current := []*node{}
	if t.root != nil {
		current = append(current, t.root)
	}
	for len(current) > 0 {
		values := make([]int, len(current))
		var next []*node
		for i, n := range current {
			values[i] = n.value
			for _, c := range []*node{n.left, n.right} {
				if c != nil {
					next = append(next, c)
				}
			}
		}
		levels = append(levels, values)
		current = next
	}
	return levels
}

// Mirror swaps the left and right child of every node, in place.
//
// Complexity: O(n) time, O(h) stack.
func (t *Tree) Mirror() { mirror(t.root) }

func mirror(n *node) {
	if n != nil {
		n.left, n.right = n.right, n.left
		mirror(n.left)
		mirror(n.right)
	}
}

// ToLevelOrder is the inverse of FromLevelOrder: a breadth-first walk that
// emits each node's value and a nil for each missing child of an existing
// node, with trailing nils removed. The empty tree gives an empty slice.
// FromLevelOrder(t.ToLevelOrder()) rebuilds the same shape.
//
// Complexity: O(n) time and space.
func (t *Tree) ToLevelOrder() []*int {
	out := []*int{}
	if t.root == nil {
		return out
	}
	q := queue.New[*node]()
	q.Enqueue(t.root)
	for !q.IsEmpty() {
		n, _ := q.Dequeue()
		if n == nil {
			out = append(out, nil)
			continue
		}
		out = append(out, Val(n.value))
		q.Enqueue(n.left) // nil children are enqueued to emit their nil
		q.Enqueue(n.right)
	}
	for len(out) > 0 && out[len(out)-1] == nil {
		out = out[:len(out)-1]
	}
	return out
}

// LCA returns the value of the lowest common ancestor of the nodes holding a
// and b. A node is its own ancestor: LCA(x, x) == x and
// LCA(parent, child) == parent. Each value is located by its FIRST occurrence
// in preorder (this only matters with duplicate values).
//
// A value that is not in the tree is ErrValueNotFound. The popular
// one-pass recursive LCA ("return whichever node you found") would answer
// with the OTHER value instead, which is wrong here.
//
// How: record the root-to-node path of each value, then walk both paths
// from the root; the last node they share is the answer.
//
// Complexity: O(n) time, O(h) space.
func (t *Tree) LCA(a, b int) (int, error) {
	pa, err := t.pathTo(a)
	if err != nil {
		return 0, err
	}
	pb, err := t.pathTo(b)
	if err != nil {
		return 0, err
	}
	var answer *node
	for i := 0; i < len(pa) && i < len(pb) && pa[i] == pb[i]; i++ {
		answer = pa[i]
	}
	return answer.value, nil // both paths start at the root, so answer != nil
}

// pathTo returns the nodes from the root down to the first node (in
// preorder) holding target.
func (t *Tree) pathTo(target int) ([]*node, error) {
	var path []*node
	var walk func(*node) bool
	walk = func(n *node) bool {
		if n == nil {
			return false
		}
		path = append(path, n)
		if n.value == target || walk(n.left) || walk(n.right) {
			return true
		}
		path = path[:len(path)-1]
		return false
	}
	if !walk(t.root) {
		return nil, fmt.Errorf("%w: %d", ErrValueNotFound, target)
	}
	return path, nil
}
