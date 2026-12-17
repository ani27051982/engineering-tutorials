# Balanced search trees (`AvlTree<T>`, `RedBlackTree<T>`)

A [binary search tree](../binarysearchtree/README.md) is only fast when it is shallow; inserting
sorted data turns it into a linked list (height n). **Self-balancing** trees restructure
themselves with **rotations** after each insert or remove so the height stays O(log n). This
folder has the two classic designs, both storing distinct values (duplicates are rejected).

```
right rotation at y        (left rotation is the mirror image)
      y              x
     / \            / \
    x   C   -->    A   y         in-order A x B y C is unchanged:
   / \                / \        a rotation never breaks the BST order
  A   B              B   C
```

## AVL tree
Every node caches its height (leaf = 1) and keeps `|height(left) - height(right)| <= 1`.
1. Insert/remove recursively, exactly like the BST (two-child removal copies the in-order
   **successor**, then removes it from the right subtree).
2. On the way back up, each node recomputes its height and checks its balance:
   - left-heavy (`> 1`): if the left child leans right, rotate it left first (LR → LL); then
     rotate the node right;
   - right-heavy (`< -1`): the mirror image (RL → RR, then rotate left).
   A child with balance 0 (only after removals) needs a **single** rotation.
3. Height bound: `h < 1.4405 · log2(n + 2) − 0.3277`.

## Red-black tree (CLRS)
Nodes are red or black; the root is black; a red node has no red child; every root-to-leaf path
has the same number of black nodes (the **black height**). Hence `h ≤ 2 · log2(n + 1)`. The
code follows CLRS literally, with a black **sentinel** `nil` standing for every leaf and the
root's parent.
- **Insert**: add a red leaf, then fix red-red violations upward: *uncle red* → recolour and move
  up two levels; *uncle black, inner child* → rotate at the parent to make it outer; *uncle black,
  outer child* → recolour and rotate at the grandparent. Finally colour the root black.
- **Delete**: splice out the node (or its successor, which takes over the node's colour). If a
  black node disappeared, run the fix-up from the node `x` that took its place, using its
  sibling `w`: *w red* → rotate to get a black sibling; *w's children both black* → recolour,
  move up; *near nephew red* → rotate at w; *far nephew red* → recolour, rotate at the parent,
  done. `x` is often `nil`: the sentinel's parent pointer (set by `transplant`) is what lets the
  fix-up find the sibling.

Left-leaning red-black trees give different shapes and are not used here.

## Complexity
| Operation | AVL | Red-black |
|---|---|---|
| `insert`, `remove`, `contains`, `min`, `max` | O(log n) | O(log n) |
| rotations per insert / remove | ≤ 2 / O(log n) | ≤ 2 / ≤ 3 |
| `inorder`, `preorder*`, `validate` | O(n) | O(n) |
| `height` | O(1) (cached) | O(n) (computed) |
| Space | O(n) + one int per node | O(n) + one colour per node |

## When to use which
- **AVL**: stricter balance (height ≈ 1.44 log n), so faster lookups; good for read-heavy data.
- **Red-black**: looser balance but cheaper, bounded restructuring on updates; the choice of
  `java.util.TreeMap`/`TreeSet`, the C++ `std::map` and the Linux kernel.
- Need only membership without order? A [hash table](../hashtable/README.md) is O(1) expected.
- In production use `TreeMap`/`TreeSet`.

## API
| Method | AVL | Red-black |
|---|---|---|
| `insert(x)`, `remove(x)` | `true` if changed | same |
| `contains(x)`, `size()`, `height()` | | |
| `min()`, `max()` | `NoSuchElementException` if empty | same |
| `inorder()` | ascending | ascending |
| `preorder()` | values | — |
| `preorderColors()` | — | `ColoredValue(value, color)`; `color.symbol()` is `"R"`/`"B"` |
| `blackHeight()` | — | black nodes root→nil (root counted, nil not) |
| `validate()` | BST order, cached heights, balance, size | root black, no red-red, equal black heights, BST order, parent links, size |

## Usage
```java
AvlTree<Integer> avl = new AvlTree<>();
for (int v = 1; v <= 7; v++) avl.insert(v);   // sorted input
avl.height();            // 3, not 7
avl.preorder();          // [4, 2, 1, 3, 6, 5, 7]

RedBlackTree<Integer> rb = new RedBlackTree<>();
for (int v = 1; v <= 5; v++) rb.insert(v);
rb.preorderColors();     // [2B, 1B, 4B, 3R, 5R]
rb.validate();           // true
```

## Common mistakes
- AVL: updating heights top-down after a rotation (update the node that moved *down* first);
  using a double rotation when the child's balance is 0; forgetting to rebalance on removal.
- Red-black: forgetting to recolour the root black after the insert fix-up; using `null` leaves,
  so the delete fix-up cannot reach the parent of a `nil` x; mixing up the "near" and "far"
  nephew in the mirror cases; giving the successor its own colour instead of the removed node's.
- Both: not checking invariants in tests. `validate()` makes every bug loud.

## How to run
`AvlTree` has a `main` that demonstrates this lesson (it covers `RedBlackTree` too) and prints
each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.balancedtree.AvlTree
# or, without make:
mvn -q compile && java -cp target/classes datastructures.balancedtree.AvlTree
```

## Related lessons
[binarysearchtree](../binarysearchtree/README.md) (the unbalanced original, same API),
[binarytree](../binarytree/README.md) (traversals), [heap](../heap/README.md) (a weaker,
cheaper order).
