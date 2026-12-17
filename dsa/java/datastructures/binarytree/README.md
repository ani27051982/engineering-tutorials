# Binary tree (`BinaryTree<T>`)

A plain binary tree: every node has at most a left and a right child. Unlike the
[binary search tree](../binarysearchtree/README.md) there is **no ordering rule**, so this lesson
is about the shape itself: building a tree from a level-order list, the classic traversals
(each written recursively *and* iteratively), height, size, mirroring and the lowest common
ancestor.

```
level order [1, 2, 3, 4, 5, null, 6, null, null, 7]

          1            preorder   (node, left, right):  1 2 4 5 7 3 6
        /   \          inorder    (left, node, right):  4 2 7 5 1 3 6
       2     3         postorder  (left, right, node):  4 7 5 2 6 3 1
      / \     \        level order:                     [[1], [2, 3], [4, 5, 6], [7]]
     4   5     6
        /
       7
```

## How it works
**Building from a level-order list** (the LeetCode format):
1. Entry 0 is the root; `[]` or a `null` root gives the empty tree.
2. Keep a FIFO queue of created nodes. Each node taken from the queue consumes the next two
   entries as its left and right child (`null` = no child) and enqueues the children it got.
3. A `null` never gets children, so `[1, null, 2, 3]` puts 3 under 2 (not at "index 3").
4. Entries left once no node waits for children must all be `null`; `[1, null, null, 5]` is an
   error because 5 would have no parent. `toLevelOrder()` is the exact inverse (BFS printing
   `null` for each missing child of a real node, trailing `null`s trimmed).

**Iterative traversals** use an explicit stack, which is what recursion does implicitly:
- preorder: pop, emit, push right then left (so left is popped first);
- inorder: push the whole left spine, pop and emit, then continue with the right child;
- postorder: one stack plus a `lastEmitted` pointer; the node on top is emitted only when it has
  no right child or its right child was the node just emitted.

**Lowest common ancestor**: find the root-to-node path of each value (first occurrence in
preorder) and walk both paths from the root while they agree; the last shared node is the LCA.
A node is its own ancestor; a missing value is an error.

## Complexity
| Operation | Time | Extra space |
|---|---|---|
| construction, `toLevelOrder` | O(n) | O(w), w = widest level |
| `size`, `height`, all traversals, `mirror` | O(n) | O(h), h = height (n if path-shaped) |
| `levelOrder` | O(n) | O(w) |
| `lca(a, b)` | O(n) | O(h) |

## When to use it
- Whenever data is naturally hierarchical without an order: expression trees, parse trees,
  decision trees, file-system-like structures, and almost every tree interview question.
- For fast search you want an ordered tree ([binarysearchtree](../binarysearchtree/README.md),
  [balancedtree](../balancedtree/README.md)) instead.

## API
| Method | Behaviour |
|---|---|
| `new BinaryTree<>(levelOrder)` | `IllegalArgumentException` if a value would have no parent |
| `size()`, `height()` | height counts nodes: empty 0, single node 1 |
| `preorder()`, `inorder()`, `postorder()` | recursive |
| `preorderIterative()`, `inorderIterative()`, `postorderIterative()` | explicit stack, same output |
| `levelOrder()` | list of levels, e.g. `[[1], [2, 3]]` |
| `mirror()` | swaps every left/right pair in place |
| `toLevelOrder()` | inverse of the constructor |
| `lca(a, b)` | value of the lowest common ancestor; `NoSuchElementException` if a value is absent |

## Usage
```java
BinaryTree<Integer> t = new BinaryTree<>(Arrays.asList(1, 2, 3, null, 4));
t.inorder();             // [2, 4, 1, 3]
t.lca(4, 3);             // 1
t.mirror();
t.toLevelOrder();        // [1, 3, 2, null, null, 4]
```
(`Arrays.asList` because `List.of` rejects `null`.)

## Common mistakes
- Building with heap indices (children of i at 2i+1, 2i+2): wrong as soon as a `null` appears.
- Iterative postorder that emits a node before its right subtree.
- Iterative preorder pushing left before right (visits right first).
- The popular one-pass LCA (`return left != null ? left : right`) silently returns the one value
  it found when the other is missing.
- Deep recursion on a degenerate (path-shaped) tree overflows the Java stack; the iterative
  versions don't.

## How to run
`BinaryTree` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=datastructures.binarytree.BinaryTree
# or, without make:
mvn -q compile && java -cp target/classes datastructures.binarytree.BinaryTree
```

## Related lessons
[binarysearchtree](../binarysearchtree/README.md), [balancedtree](../balancedtree/README.md),
[stack](../stack/README.md) (the explicit stack), [queue](../queue/README.md) (level order),
[bfs](../../algorithms/graphtraversal/bfs/README.md) and [dfs](../../algorithms/graphtraversal/dfs/README.md).
