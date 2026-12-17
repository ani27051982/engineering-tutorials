// Red-black tree of distinct ints following CLRS insert and delete with a
// shared black sentinel, plus traversals, heights and validation.
//
// Author: Animesh Kumar Dubey

package balancedtree

// Color is the colour of a red-black tree node.
type Color uint8

// The two node colours. The zero value is Black, so the sentinel created by
// NewRedBlack is black without being told.
const (
	Black Color = iota
	Red
)

// String returns "R" or "B", the spelling used by PreOrderColors' fixtures.
func (c Color) String() string {
	if c == Red {
		return "R"
	}
	return "B"
}

// rbNode is a node of a RedBlackTree. Leaves and the root's parent are the
// tree's shared black sentinel, never nil.
type rbNode struct {
	value               int
	color               Color
	left, right, parent *rbNode
}

// ColoredValue is one entry of PreOrderColors.
type ColoredValue struct {
	Value int
	Color Color
}

// RedBlackTree is a red-black tree of distinct ints that follows CLRS
// (Introduction to Algorithms, 3rd/4th ed.) RB-INSERT and RB-DELETE
// literally, with a single black sentinel node standing for every leaf and
// for the root's parent.
//
// Red-black properties (checked by Validate):
//  1. every node is red or black;
//  2. the root is black;
//  3. every leaf (the sentinel) is black;
//  4. a red node has two black children (no red-red edge);
//  5. every path from a node down to a leaf has the same number of black
//     nodes.
//
// 4 and 5 together mean the longest path is at most twice the shortest, so
// the height is at most 2*log2(n+1).
//
// Why a sentinel instead of nil? RB-DELETE-FIXUP starts at the node x that
// replaced the removed one, and x is often a leaf. With a sentinel, x still
// has a parent pointer (set by transplant), so the fix-up can find x's
// sibling; with nil it could not.
//
// The zero value is not ready to use; call NewRedBlack.
type RedBlackTree struct {
	sentinel *rbNode // CLRS's T.nil: the black leaf shared by every path
	root     *rbNode
	size     int
}

// NewRedBlack returns an empty red-black tree.
func NewRedBlack() *RedBlackTree {
	sentinel := &rbNode{color: Black}
	sentinel.left, sentinel.right, sentinel.parent = sentinel, sentinel, sentinel
	return &RedBlackTree{sentinel: sentinel, root: sentinel}
}

// leftRotate is CLRS LEFT-ROTATE: x's right child y takes x's place and x
// becomes y's left child. It keeps BST order and fixes all parent links.
//
// Complexity: O(1).
func (t *RedBlackTree) leftRotate(x *rbNode) {
	y := x.right
	x.right = y.left
	if y.left != t.sentinel {
		y.left.parent = x
	}
	y.parent = x.parent
	switch {
	case x.parent == t.sentinel:
		t.root = y
	case x == x.parent.left:
		x.parent.left = y
	default:
		x.parent.right = y
	}
	y.left = x
	x.parent = y
}

// rightRotate is the mirror image of leftRotate.
func (t *RedBlackTree) rightRotate(x *rbNode) {
	y := x.left
	x.left = y.right
	if y.right != t.sentinel {
		y.right.parent = x
	}
	y.parent = x.parent
	switch {
	case x.parent == t.sentinel:
		t.root = y
	case x == x.parent.right:
		x.parent.right = y
	default:
		x.parent.left = y
	}
	y.right = x
	x.parent = y
}

// find returns the node holding x, or nil (not the sentinel) if absent.
func (t *RedBlackTree) find(x int) *rbNode {
	for n := t.root; n != t.sentinel; {
		if x == n.value {
			return n
		}
		if x < n.value {
			n = n.left
		} else {
			n = n.right
		}
	}
	return nil
}

// Insert adds x and reports whether it was new (duplicates are rejected).
// RB-INSERT: an ordinary BST insert of a RED node, then RB-INSERT-FIXUP to
// repair a red node with a red parent.
//
// Complexity: O(log n); at most two rotations.
func (t *RedBlackTree) Insert(x int) bool {
	parent, n := t.sentinel, t.root
	for n != t.sentinel {
		if x == n.value {
			return false
		}
		parent = n
		if x < n.value {
			n = n.left
		} else {
			n = n.right
		}
	}
	z := &rbNode{value: x, color: Red, left: t.sentinel, right: t.sentinel, parent: parent}
	switch {
	case parent == t.sentinel:
		t.root = z
	case x < parent.value:
		parent.left = z
	default:
		parent.right = z
	}
	t.insertFixup(z)
	t.size++
	return true
}

// insertFixup is RB-INSERT-FIXUP. While z's parent is red (a red-red edge):
//
//   - case 1, the uncle is red: recolour parent and uncle black and the
//     grandparent red, then continue from the grandparent;
//   - case 2, the uncle is black and z is an "inner" child (left-right or
//     right-left): rotate at the parent to turn it into case 3;
//   - case 3, the uncle is black and z is an "outer" child: colour the
//     parent black, the grandparent red and rotate at the grandparent.
//
// Finally the root is coloured black: case 1 may have reddened it.
func (t *RedBlackTree) insertFixup(z *rbNode) {
	for z.parent.color == Red {
		if z.parent == z.parent.parent.left {
			uncle := z.parent.parent.right
			if uncle.color == Red { // case 1
				z.parent.color = Black
				uncle.color = Black
				z.parent.parent.color = Red
				z = z.parent.parent
				continue
			}
			if z == z.parent.right { // case 2
				z = z.parent
				t.leftRotate(z)
			}
			z.parent.color = Black // case 3
			z.parent.parent.color = Red
			t.rightRotate(z.parent.parent)
		} else { // mirror image: parent is a right child
			uncle := z.parent.parent.left
			if uncle.color == Red {
				z.parent.color = Black
				uncle.color = Black
				z.parent.parent.color = Red
				z = z.parent.parent
				continue
			}
			if z == z.parent.left {
				z = z.parent
				t.rightRotate(z)
			}
			z.parent.color = Black
			z.parent.parent.color = Red
			t.leftRotate(z.parent.parent)
		}
	}
	t.root.color = Black
}

// transplant is CLRS RB-TRANSPLANT: v takes u's place under u's parent.
// v.parent is set even when v is the sentinel; the delete fix-up relies on
// it.
func (t *RedBlackTree) transplant(u, v *rbNode) {
	switch {
	case u.parent == t.sentinel:
		t.root = v
	case u == u.parent.left:
		u.parent.left = v
	default:
		u.parent.right = v
	}
	v.parent = u.parent
}

// minimum returns the leftmost node of the subtree under n (n != sentinel).
func (t *RedBlackTree) minimum(n *rbNode) *rbNode {
	for n.left != t.sentinel {
		n = n.left
	}
	return n
}

// Remove deletes x and reports whether it was present. RB-DELETE: a node
// with at most one child is replaced by that child; a node with two children
// is replaced by its in-order SUCCESSOR y, which takes over the removed
// node's colour. If the colour that disappeared from the tree was black,
// some path is one black node short and RB-DELETE-FIXUP repairs it.
//
// Complexity: O(log n); at most three rotations.
func (t *RedBlackTree) Remove(x int) bool {
	z := t.find(x)
	if z == nil {
		return false
	}
	y, removedColor := z, z.color
	var fix *rbNode // CLRS's x: the node that moved into y's old position
	switch {
	case z.left == t.sentinel:
		fix = z.right
		t.transplant(z, z.right)
	case z.right == t.sentinel:
		fix = z.left
		t.transplant(z, z.left)
	default:
		y = t.minimum(z.right)
		removedColor = y.color
		fix = y.right
		if y.parent == z {
			fix.parent = y // fix may be the sentinel: give it a parent
		} else {
			t.transplant(y, y.right)
			y.right = z.right
			y.right.parent = y
		}
		t.transplant(z, y)
		y.left = z.left
		y.left.parent = y
		y.color = z.color
	}
	if removedColor == Black {
		t.deleteFixup(fix)
	}
	t.size--
	return true
}

// deleteFixup is RB-DELETE-FIXUP. x carries an "extra black". While x is a
// black non-root node, with w its sibling (x is a left child; the other
// branch is the mirror image):
//
//   - case 1, w is red: recolour w black and the parent red, rotate left at
//     the parent; the new sibling is black, so go on to cases 2-4;
//   - case 2, w is black with two black children: colour w red and move the
//     extra black up to the parent;
//   - case 3, w is black, its near (left) child red and far (right) child
//     black: swap colours of w and its near child, rotate right at w;
//     this gives case 4;
//   - case 4, w is black with a red far child: w takes the parent's colour,
//     the parent and the far child become black, rotate left at the parent;
//     done (x = root ends the loop).
//
// Finally x is coloured black (absorbing the extra black of a red x).
func (t *RedBlackTree) deleteFixup(x *rbNode) {
	for x != t.root && x.color == Black {
		if x == x.parent.left {
			w := x.parent.right
			if w.color == Red { // case 1
				w.color = Black
				x.parent.color = Red
				t.leftRotate(x.parent)
				w = x.parent.right
			}
			if w.left.color == Black && w.right.color == Black { // case 2
				w.color = Red
				x = x.parent
				continue
			}
			if w.right.color == Black { // case 3
				w.left.color = Black
				w.color = Red
				t.rightRotate(w)
				w = x.parent.right
			}
			w.color = x.parent.color // case 4
			x.parent.color = Black
			w.right.color = Black
			t.leftRotate(x.parent)
			x = t.root
		} else { // mirror image: x is a right child
			w := x.parent.left
			if w.color == Red {
				w.color = Black
				x.parent.color = Red
				t.rightRotate(x.parent)
				w = x.parent.left
			}
			if w.right.color == Black && w.left.color == Black {
				w.color = Red
				x = x.parent
				continue
			}
			if w.left.color == Black {
				w.right.color = Black
				w.color = Red
				t.leftRotate(w)
				w = x.parent.left
			}
			w.color = x.parent.color
			x.parent.color = Black
			w.left.color = Black
			t.rightRotate(x.parent)
			x = t.root
		}
	}
	x.color = Black
}

// Contains reports whether x is stored.
//
// Complexity: O(log n).
func (t *RedBlackTree) Contains(x int) bool { return t.find(x) != nil }

// Size returns the number of values.
//
// Complexity: O(1).
func (t *RedBlackTree) Size() int { return t.size }

// Height returns the number of nodes on the longest root-to-leaf path, the
// sentinel leaves not counted (0 for the empty tree).
//
// Complexity: O(n).
func (t *RedBlackTree) Height() int {
	var height func(*rbNode) int
	height = func(n *rbNode) int {
		if n == t.sentinel {
			return 0
		}
		return 1 + max(height(n.left), height(n.right))
	}
	return height(t.root)
}

// BlackHeight returns the number of black nodes on a path from the root
// down to a leaf, root included and the sentinel leaf excluded: 0 for the
// empty tree, 1 for a single node. Property 5 makes every path agree, so
// following left children is enough.
//
// Complexity: O(log n).
func (t *RedBlackTree) BlackHeight() int {
	bh := 0
	for n := t.root; n != t.sentinel; n = n.left {
		if n.color == Black {
			bh++
		}
	}
	return bh
}

// Min returns the smallest value, or ErrEmpty.
//
// Complexity: O(log n).
func (t *RedBlackTree) Min() (int, error) {
	if t.root == t.sentinel {
		return 0, ErrEmpty
	}
	return t.minimum(t.root).value, nil
}

// Max returns the largest value, or ErrEmpty.
//
// Complexity: O(log n).
func (t *RedBlackTree) Max() (int, error) {
	if t.root == t.sentinel {
		return 0, ErrEmpty
	}
	n := t.root
	for n.right != t.sentinel {
		n = n.right
	}
	return n.value, nil
}

// InOrder returns the values in ascending order (never nil).
//
// Complexity: O(n).
func (t *RedBlackTree) InOrder() []int {
	out := make([]int, 0, t.size)
	var walk func(*rbNode)
	walk = func(n *rbNode) {
		if n != t.sentinel {
			walk(n.left)
			out = append(out, n.value)
			walk(n.right)
		}
	}
	walk(t.root)
	return out
}

// PreOrderColors returns the nodes in preorder with their colours; it pins
// down both the shape and the colouring (never nil).
//
// Complexity: O(n).
func (t *RedBlackTree) PreOrderColors() []ColoredValue {
	out := make([]ColoredValue, 0, t.size)
	var walk func(*rbNode)
	walk = func(n *rbNode) {
		if n != t.sentinel {
			out = append(out, ColoredValue{n.value, n.color})
			walk(n.left)
			walk(n.right)
		}
	}
	walk(t.root)
	return out
}

// Validate reports whether the red-black properties hold, plus strict BST
// order, consistent parent links and a matching size. It is always true for
// a correct implementation; tests call it after every operation.
//
// Complexity: O(n).
func (t *RedBlackTree) Validate() bool {
	if t.root.color != Black || t.sentinel.color != Black {
		return false
	}
	if t.root != t.sentinel && t.root.parent != t.sentinel {
		return false
	}
	// check returns (ok, black height below n, node count).
	var check func(n *rbNode, lo, hi *int) (bool, int, int)
	check = func(n *rbNode, lo, hi *int) (bool, int, int) {
		if n == t.sentinel {
			return true, 0, 0
		}
		if (lo != nil && n.value <= *lo) || (hi != nil && n.value >= *hi) {
			return false, 0, 0
		}
		for _, child := range []*rbNode{n.left, n.right} {
			if child != t.sentinel && child.parent != n {
				return false, 0, 0
			}
			if n.color == Red && child.color == Red {
				return false, 0, 0
			}
		}
		okL, bl, sl := check(n.left, lo, &n.value)
		okR, br, sr := check(n.right, &n.value, hi)
		bh := bl
		if n.color == Black {
			bh++
		}
		return okL && okR && bl == br, bh, 1 + sl + sr
	}
	ok, _, count := check(t.root, nil, nil)
	return ok && count == t.size
}
