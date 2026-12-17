// AVL tree of distinct ints with rotation-based rebalancing, insert, remove,
// lookup, min and max, traversals and an invariant validator.
//
// Author: Animesh Kumar Dubey

package balancedtree

// avlNode is a node of an AVLTree. height is the number of nodes on the
// longest downward path from this node (a leaf has height 1).
type avlNode struct {
	value       int
	height      int
	left, right *avlNode
}

// h returns the height of n, 0 for nil.
func h(n *avlNode) int {
	if n == nil {
		return 0
	}
	return n.height
}

// update recomputes n.height from its children. Children must be up to date
// first, which is why rotations update the LOWER node before the upper one.
func update(n *avlNode) { n.height = 1 + max(h(n.left), h(n.right)) }

// balance returns height(left) - height(right).
func balance(n *avlNode) int { return h(n.left) - h(n.right) }

// AVLTree is a self-balancing binary search tree of distinct ints (Adelson-
// Velsky and Landis, 1962).
//
// Invariants (checked by Validate):
//   - strict BST order: left subtree < node < right subtree;
//   - every node's stored height equals 1 + the larger child height;
//   - every node has |balance| <= 1;
//   - size equals the number of nodes.
//
// The zero value is an empty tree ready to use.
type AVLTree struct {
	root *avlNode
	size int
}

// NewAVL returns an empty AVL tree.
func NewAVL() *AVLTree { return &AVLTree{} }

// rotateRight lifts y's left child x into y's place:
//
//	    y            x
//	   / \          / \
//	  x   C   ->   A   y
//	 / \              / \
//	A   B            B   C
//
// y is now BELOW x, so y's height is updated first, then x's.
func rotateRight(y *avlNode) *avlNode {
	x := y.left
	y.left, x.right = x.right, y
	update(y)
	update(x)
	return x
}

// rotateLeft is the mirror image of rotateRight.
func rotateLeft(x *avlNode) *avlNode {
	y := x.right
	x.right, y.left = y.left, x
	update(x)
	update(y)
	return y
}

// rebalance updates n's height and, if n is out of balance, rotates:
//
//   - balance > 1 (left too tall): if the left child leans right
//     (balance < 0, the "left-right" case) rotate it left first; then
//     rotate n right.
//   - balance < -1: the mirror image.
//
// A child with balance 0 (only possible after a removal) gets a SINGLE
// rotation; a double rotation there would leave n unbalanced.
func rebalance(n *avlNode) *avlNode {
	update(n)
	switch b := balance(n); {
	case b > 1:
		if balance(n.left) < 0 {
			n.left = rotateLeft(n.left)
		}
		return rotateRight(n)
	case b < -1:
		if balance(n.right) > 0 {
			n.right = rotateRight(n.right)
		}
		return rotateLeft(n)
	}
	return n
}

// Insert adds x and reports whether it was new (duplicates are rejected and
// change nothing). The recursive insert rebalances every node on the way back
// up.
//
// Complexity: O(log n).
func (t *AVLTree) Insert(x int) bool {
	var added bool
	var rec func(*avlNode) *avlNode
	rec = func(n *avlNode) *avlNode {
		switch {
		case n == nil:
			added = true
			return &avlNode{value: x, height: 1}
		case x == n.value:
			return n
		case x < n.value:
			n.left = rec(n.left)
		default:
			n.right = rec(n.right)
		}
		return rebalance(n)
	}
	t.root = rec(t.root)
	if added {
		t.size++
	}
	return added
}

// Remove deletes x and reports whether it was present. A node with two
// children takes the value of its in-order SUCCESSOR (the minimum of its
// right subtree), and the successor is then removed from the right subtree,
// as in the unbalanced BST. Every node on the way back up is rebalanced.
//
// Complexity: O(log n).
func (t *AVLTree) Remove(x int) bool {
	var removed bool
	var rec func(n *avlNode, x int) *avlNode
	rec = func(n *avlNode, x int) *avlNode {
		if n == nil {
			return nil
		}
		switch {
		case x < n.value:
			n.left = rec(n.left, x)
		case x > n.value:
			n.right = rec(n.right, x)
		default:
			removed = true
			if n.left == nil {
				return n.right // already balanced: it was a valid subtree
			}
			if n.right == nil {
				return n.left
			}
			succ := n.right
			for succ.left != nil {
				succ = succ.left
			}
			n.value = succ.value
			n.right = rec(n.right, succ.value)
		}
		return rebalance(n)
	}
	t.root = rec(t.root, x)
	if removed {
		t.size--
	}
	return removed
}

// Contains reports whether x is stored.
//
// Complexity: O(log n).
func (t *AVLTree) Contains(x int) bool {
	for n := t.root; n != nil; {
		if x == n.value {
			return true
		}
		if x < n.value {
			n = n.left
		} else {
			n = n.right
		}
	}
	return false
}

// Size returns the number of values.
//
// Complexity: O(1).
func (t *AVLTree) Size() int { return t.size }

// Height returns the number of nodes on the longest root-to-leaf path (0 for
// the empty tree). It is the root's stored height.
//
// Complexity: O(1).
func (t *AVLTree) Height() int { return h(t.root) }

// Min returns the smallest value, or ErrEmpty.
//
// Complexity: O(log n).
func (t *AVLTree) Min() (int, error) {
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
// Complexity: O(log n).
func (t *AVLTree) Max() (int, error) {
	if t.root == nil {
		return 0, ErrEmpty
	}
	n := t.root
	for n.right != nil {
		n = n.right
	}
	return n.value, nil
}

// InOrder returns the values in ascending order (never nil).
//
// Complexity: O(n).
func (t *AVLTree) InOrder() []int {
	out := make([]int, 0, t.size)
	var walk func(*avlNode)
	walk = func(n *avlNode) {
		if n != nil {
			walk(n.left)
			out = append(out, n.value)
			walk(n.right)
		}
	}
	walk(t.root)
	return out
}

// PreOrder returns the values in preorder (node, left, right); together
// with InOrder it pins down the exact shape.
//
// Complexity: O(n).
func (t *AVLTree) PreOrder() []int {
	out := make([]int, 0, t.size)
	var walk func(*avlNode)
	walk = func(n *avlNode) {
		if n != nil {
			out = append(out, n.value)
			walk(n.left)
			walk(n.right)
		}
	}
	walk(t.root)
	return out
}

// Validate reports whether every AVL invariant holds: strict BST order,
// correct stored heights, |balance| <= 1 everywhere and a matching size. It
// is always true for a correct implementation; tests call it after every
// operation.
//
// Complexity: O(n).
func (t *AVLTree) Validate() bool {
	// check returns (ok, real height, node count) of the subtree under n,
	// whose values must lie strictly between lo and hi (nil = unbounded).
	var check func(n *avlNode, lo, hi *int) (bool, int, int)
	check = func(n *avlNode, lo, hi *int) (bool, int, int) {
		if n == nil {
			return true, 0, 0
		}
		if (lo != nil && n.value <= *lo) || (hi != nil && n.value >= *hi) {
			return false, 0, 0
		}
		okL, hl, sl := check(n.left, lo, &n.value)
		okR, hr, sr := check(n.right, &n.value, hi)
		height := 1 + max(hl, hr)
		diff := hl - hr
		ok := okL && okR && diff >= -1 && diff <= 1 && n.height == height
		return ok, height, 1 + sl + sr
	}
	ok, _, count := check(t.root, nil, nil)
	return ok && count == t.size
}
