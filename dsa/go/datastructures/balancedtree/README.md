# Balanced search trees: AVL and red-black (Go)

Package `tutorials/dsa/datastructures/balancedtree`: `avl_tree.go`
(`AVLTree`), `red_black_tree.go` (`RedBlackTree`, CLRS), `balancedtree.go`
(package doc, `ErrEmpty`).

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/balancedtree/demo
```

## What it is

A plain binary search tree (`datastructures/binarysearchtree`) costs O(h)
per operation, and sorted input makes h = n. A **self-balancing** BST
restructures itself with **rotations** after every insert and remove so that
h stays O(log n). Both trees here store distinct ints.

A rotation moves one node up and its parent down while keeping BST order:

```
      y      rotate right       x
     / \     ------------>     / \
    x   C                     A   y
   / \       <------------       / \
  A   B       rotate left       B   C
```

* **AVL tree**: each node stores its height, and the heights of its two
  subtrees differ by at most 1. Strictly balanced: h < 1.4405 log2(n+2).
* **Red-black tree**: each node is red or black; the root and the leaves are
  black, a red node has no red child, and every root-to-leaf path has the
  same number of black nodes. Looser: h <= 2 log2(n+1), but fewer rotations
  per update.

## How it works

### AVL (recursive insert/remove)

After the recursive call returns, every node on the way back up updates its
height and checks `balance = height(left) - height(right)`:

| Situation | Fix |
|---|---|
| balance > 1, left child balance >= 0 (LL) | rotate right |
| balance > 1, left child balance < 0 (LR) | rotate left at the left child, then right |
| balance < -1, right child balance <= 0 (RR) | rotate left |
| balance < -1, right child balance > 0 (RL) | rotate right at the right child, then left |

A child with balance 0 only happens after a removal and gets a single
rotation. Removing a node with two children copies its in-order successor
into it and removes the successor from the right subtree (as in the BST
lesson). Rotations update the node that moved DOWN first, then the new
subtree root.

### Red-black (CLRS, with a sentinel)

One black **sentinel** node stands for every leaf and for the root's parent,
so the fix-ups can always read `x.parent` and `x.color`, even at a leaf.

* **Insert**: BST insert of a RED node, then fix a red node `z` with a red
  parent: (1) red uncle: recolour parent and uncle black, grandparent red,
  continue from the grandparent; (2) black uncle and `z` an inner child:
  rotate at the parent; (3) black uncle, outer child: recolour and rotate at
  the grandparent. Finally colour the root black.
* **Delete**: a node with two children is replaced by its in-order
  successor, which takes over its colour. If a BLACK node left the tree, the
  node `x` that took its place carries an "extra black", removed by four
  cases on `x`'s sibling `w`: (1) `w` red: rotate to get a black sibling;
  (2) `w` black with black children: recolour `w`, move up; (3) `w`'s near
  child red, far child black: rotate at `w`; (4) `w`'s far child red: rotate
  at the parent, done. Each case has a mirror image.

Both trees follow fixed rules, so the shape after a sequence of operations is
deterministic; the shared fixtures compare `PreOrder` (AVL) and
`PreOrderColors` (red-black) exactly. Left-leaning red-black trees give other
shapes and are not used.

## Complexity

| Operation | AVL | Red-black |
|---|---|---|
| `Insert`, `Remove`, `Contains`, `Min`, `Max` | O(log n) | O(log n) |
| rotations per insert | at most 2 | at most 2 |
| rotations per remove | O(log n) | at most 3 |
| `Height` | O(1) (stored) | O(n) |
| `InOrder`, `PreOrder(Colors)`, `Validate` | O(n) | O(n) |
| worst-case height | < 1.4405 log2(n+2) | <= 2 log2(n+1) |

## When to use which

* Any ordered set/map with guaranteed O(log n): sorted iteration, min/max,
  floor/ceiling, range queries. Hash tables cannot do these.
* **AVL** for lookup-heavy workloads (shallower trees).
* **Red-black** for update-heavy workloads (fewer rotations); it is what
  Java's `TreeMap`, C++'s `std::map` and the Linux kernel use.
* For read-mostly data a sorted slice plus binary search is simpler and
  faster; for disk-based data use B-trees.

## API

```go
var ErrEmpty

func NewAVL() *AVLTree                  // the zero value also works
func NewRedBlack() *RedBlackTree
// both:
Insert(x int) bool    // false on duplicate
Remove(x int) bool    // false if absent
Contains(x int) bool
Size() int
Height() int          // nodes on the longest path; empty 0
Min() (int, error)    // ErrEmpty
Max() (int, error)
InOrder() []int
Validate() bool       // every invariant; always true for a correct tree
// AVL only:
PreOrder() []int
// red-black only:
type Color; const Black, Red        // String(): "B" / "R"
type ColoredValue struct { Value int; Color Color }
PreOrderColors() []ColoredValue
BlackHeight() int
```

## Usage

```go
avl := balancedtree.NewAVL()
rb := balancedtree.NewRedBlack()
for v := 1; v <= 7; v++ { // sorted input: a plain BST would be a path
    avl.Insert(v)
    rb.Insert(v)
}
fmt.Println(avl.PreOrder(), avl.Height())  // [4 2 1 3 6 5 7] 3
fmt.Println(rb.Height(), rb.BlackHeight()) // 4 2
```

## Common mistakes

* **Updating heights top-down after a rotation** (AVL): the new subtree root
  reads its child's stale height. Update the lower node first.
* **Double-rotating when the child's balance is 0** (AVL removal): a single
  rotation is the correct fix.
* **Forgetting to rebalance on the way up after a removal**, not only after
  insertion.
* **Using nil for leaves in the red-black delete fix-up**: when the removed
  node had no children, `x` is a leaf and the fix-up must still reach its
  parent. The sentinel (whose parent is set by transplant) solves this.
* **Not recolouring the root black** at the end of the insert fix-up.
* **Mixing CLRS with left-leaning rules**: both are valid red-black trees,
  but the shapes differ.

## Related lessons

* `datastructures/binarysearchtree`: the unbalanced tree these improve on.
* `datastructures/heap`: when you only need the minimum.
* `datastructures/hashtable`: unordered O(1) maps.
