# Binary search tree (`BinarySearchTree<T>`)

A binary tree where, for every node, everything in the left subtree is **smaller** and
everything in the right subtree is **larger**. That rule lets search, insert and remove follow
one root-to-leaf path. This tree is **unbalanced** and stores each value once (a set).

```
        50
      /    \
    30      70          inorder:  20 30 40 50 60 65 70 80  (always sorted)
   /  \    /  \         preorder: 50 30 20 40 70 60 65 80
  20  40  60  80
            \
            65
```

## When to use it
- Ordered data with frequent inserts/removals and queries like min, max, "all values in order".
- In production use a balanced tree (`java.util.TreeMap`/`TreeSet`): an unbalanced BST fed
  sorted input degenerates into a linked list.

## Complexity (h = height)
| Operation | Average (random input) | Worst (sorted input) |
|---|---|---|
| `insert`, `contains`, `remove`, `min`, `max` | O(log n) | O(n) |
| `inorder`, `preorder`, `height` | O(n) | O(n) |
| `size` | O(1) | O(1) |
| Space | O(n) nodes, O(h) recursion | |

## API
| Method | Behaviour |
|---|---|
| `insert(x)` | `true` if added, `false` for a duplicate |
| `contains(x)` | membership |
| `remove(x)` | `true` if removed; two-child nodes take their **in-order successor** |
| `min()`, `max()` | `NoSuchElementException` on an empty tree |
| `height()` | nodes on the longest root-to-leaf path; empty tree = 0 |
| `size()`, `inorder()`, `preorder()` | |

## Usage
```java
BinarySearchTree<Integer> t = new BinarySearchTree<>();
for (int v : new int[] {50, 30, 70}) t.insert(v);
t.contains(30);     // true
t.remove(50);       // root replaced by its successor 70
List<Integer> sorted = t.inorder(); // [30, 70]
```

## Removing a node
1. **Leaf**: unlink it.
2. **One child**: replace the node by its child.
3. **Two children**: copy the in-order successor (smallest value of the right subtree) into the
   node, then delete the successor from the right subtree (it has no left child, so that is case 1
   or 2).

## Common mistakes
- In the two-child case, splicing in a child instead of the successor (breaks the BST rule).
- Decrementing `size` twice in the two-child case (once for the node, once for the successor).
- Treating height as edges in one place and nodes in another; here a single node has height 1.
- Assuming O(log n) without balancing.

## How to run
`BinarySearchTree` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=datastructures.binarysearchtree.BinarySearchTree
# or, without make:
mvn -q compile && java -cp target/classes datastructures.binarysearchtree.BinarySearchTree
```
