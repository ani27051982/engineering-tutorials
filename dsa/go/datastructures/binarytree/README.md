# Binary tree (Go)

Package `tutorials/dsa/datastructures/binarytree`, file `binary_tree.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/binarytree/demo
```

## What it is

A plain binary tree of ints: every node has at most a left and a right
child, and values are in **no particular order** (that is what makes it
different from `datastructures/binarysearchtree`). The shape is the data, so
the tree is built from, and printed back to, a LeetCode-style **level-order
list with nulls**:

```
[1, 2, 3, null, 4]   ->        1
                             /   \
                            2     3
                             \
                              4
```

## How it works

**Building from level order** (`FromLevelOrder`):

1. Entry 0 is the root; an empty list or a null root is the empty tree.
2. Created nodes wait in a FIFO queue. Each one, in turn, takes the next two
   entries as its left and right child (null = no child) and enqueues the
   children it got.
3. A null creates no node, so it never takes children: in `[1, null, 2, 3]`
   the 3 is the left child of 2.
4. Missing trailing entries count as null; leftover entries once no node is
   waiting must all be null, otherwise a value would have no parent and the
   list is rejected (`ErrInvalidLevelOrder`).

`ToLevelOrder` is the inverse: a BFS that writes each node's value and a null
for each missing child, with trailing nulls trimmed.

**Traversals** (all O(n)):

| Order | Visit | `[1,2,3,null,4]` |
|---|---|---|
| preorder | node, left, right | 1 2 4 3 |
| in-order | left, node, right | 2 4 1 3 |
| postorder | left, right, node | 4 2 3 1 |
| level order | level by level | [[1] [2 3] [4]] |

Each depth-first order exists twice: recursive, and iterative with an explicit
stack (the tutorial `datastructures/stack`):

* preorder: pop a node, visit it, push the RIGHT child then the left (so the
  left is popped first);
* in-order: push the whole left spine, pop and visit, continue with the
  popped node's right subtree;
* postorder (one stack): a node on top of the stack is emitted only once its
  right subtree is finished, i.e. it has no right child or that child is the
  node emitted last.

**Lowest common ancestor** (`LCA(a, b)`): record the root-to-node path of
each value (first occurrence in preorder), walk both paths from the root, and
answer the last node they share. A node is its own ancestor; a value missing
from the tree is `ErrValueNotFound`.

**Mirror** swaps left and right everywhere; **Height** counts nodes on the
longest root-to-leaf path (empty 0, one node 1).

## Complexity

`h` is the height, `w` the widest level.

| Operation | Time | Extra space |
|---|---|---|
| `FromLevelOrder`, `ToLevelOrder`, `LevelOrder` | O(n) | O(w) |
| traversals (both kinds), `Size`, `Height`, `Mirror` | O(n) | O(h) |
| `LCA` | O(n) | O(h) |

## When to use it

* Expression trees, syntax trees, decision trees, Huffman trees: shapes that
  carry meaning without an ordering.
* As the warm-up for every tree algorithm; the traversals here are the
  skeletons of most tree interview problems.
* If you need fast search by value, use an ordered tree
  (`binarysearchtree`, `balancedtree`) instead: here a lookup is O(n).

## API

```go
var ErrInvalidLevelOrder, ErrValueNotFound
func Val(v int) *int                          // helper for level-order lists
func FromLevelOrder(values []*int) (*Tree, error)
(t) Size() int
(t) Height() int
(t) PreOrder(), InOrder(), PostOrder() []int
(t) PreOrderIterative(), InOrderIterative(), PostOrderIterative() []int
(t) LevelOrder() [][]int
(t) Mirror()
(t) ToLevelOrder() []*int                     // nil entries are nulls
(t) LCA(a, b int) (int, error)
```

## Usage

```go
v := binarytree.Val
tree, _ := binarytree.FromLevelOrder([]*int{v(1), v(2), v(3), nil, v(4)})
fmt.Println(tree.InOrderIterative()) // [2 4 1 3]
lca, _ := tree.LCA(4, 3)
fmt.Println(lca)                     // 1
```

## Common mistakes

* **Giving children to null entries** while building: the 3 in
  `[1, null, 2, 3]` belongs to 2.
* **Accepting leftover values** that have no parent (`[1, null, null, 5]`).
* **Postorder with one stack**: emitting a node when its left subtree is done
  puts it before its right subtree. Track the last emitted node.
* **Preorder pushing left before right**: the stack then visits right first.
* **LCA returning "the node found"** when the other value is missing: the
  popular one-pass recursion does this; check that both values exist.
* **Height in edges vs nodes**: this module counts nodes (single node = 1).

## Related lessons

* `datastructures/binarysearchtree` and `datastructures/balancedtree`:
  ordered binary trees.
* `datastructures/stack` and `datastructures/queue`: used by the iterative
  traversals and the level-order builder.
* `algorithms/graphtraversal/bfs`, `algorithms/graphtraversal/dfs`: the same
  two traversal styles on general graphs.
