# Binary search tree (Go)

Package `tutorials/dsa/datastructures/binarysearchtree`, file `bst.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/binarysearchtree/demo
```

## What it is

A binary tree of ints where, for every node, all values in the left subtree
are smaller and all values in the right subtree are larger. That ordering lets
each lookup discard one subtree per step. Duplicates are rejected.

This tree is **unbalanced**: nothing reshapes it. Inserting sorted values
builds a chain, and every operation then costs O(n).

```
        50                 1
      /    \                \
    30      70               2
   /  \    /  \               \
  20  40  60  80               3   <- sorted inserts: height = size
```

## When to use it

* Ordered data with frequent inserts, deletes and range or min/max queries.
* In production prefer a balanced tree (AVL, red-black, B-tree) or a sorted
  slice plus binary search for read-mostly data. Go's built-in map is a hash
  table and does not keep keys in order.

## Complexity

`h` is the height: O(log n) for a balanced shape, O(n) in the worst case.

| Operation | Time |
|---|---|
| `Insert`, `Contains`, `Remove`, `Min`, `Max` | O(h) |
| `Height`, `InOrder`, `PreOrder` | O(n) |
| `Size` | O(1) |

## Removing a node

* **Leaf**: unlink it.
* **One child**: the child takes its place.
* **Two children**: copy the **in-order successor** (smallest value in the
  right subtree) into the node, then delete the successor from the right
  subtree. The successor has no left child, so that second delete is easy.

## API

```go
func New() *Tree                // the zero value also works
func (t *Tree) Insert(x int) bool // false on duplicate
func (t *Tree) Contains(x int) bool
func (t *Tree) Remove(x int) bool // false if absent
func (t *Tree) Min() (int, error) // ErrEmpty on an empty tree
func (t *Tree) Max() (int, error)
func (t *Tree) Height() int       // empty = 0, one node = 1
func (t *Tree) Size() int
func (t *Tree) InOrder() []int    // ascending, never nil
func (t *Tree) PreOrder() []int   // root, left, right
```

## Usage

```go
t := binarysearchtree.New()
for _, v := range []int{8, 3, 10, 1, 6, 14} {
    t.Insert(v)
}
fmt.Println(t.InOrder()) // [1 3 6 8 10 14]
t.Remove(8)              // root with two children
fmt.Println(t.PreOrder()) // [10 3 1 6 14]
```

## Common mistakes

* **Forgetting to delete the successor** after copying it up: the value then
  appears twice.
* **Using the predecessor in one language and the successor in another.**
  Both are valid BST deletes but give different shapes; the shared fixtures
  pin the successor.
* **Decrementing `size` when nothing was removed.**
* **Defining height inconsistently.** Here an empty tree has height 0 and a
  single node has height 1 (counting nodes, not edges).
* **Assuming O(log n)** without balancing: sorted input makes a linked list.
