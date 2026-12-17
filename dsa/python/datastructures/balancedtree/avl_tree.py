"""AVL tree: a binary search tree that rebalances itself after every insert and remove.

A plain BST degrades into a linked list on sorted input (height n). An AVL tree
stores each node's height and keeps, for every node,

    balance(node) = height(left) - height(right)   in  {-1, 0, +1}.

That bound forces the height below ``1.4405 * log2(n + 2) - 0.3277``, so every
search, insert and remove is O(log n).

After the recursive insert/remove, every node on the way back up is repaired:

* ``balance > 1`` (left-heavy): if the left child leans right (``balance < 0``)
  rotate LEFT at the left child first (the left-right case); then rotate RIGHT.
* ``balance < -1`` (right-heavy): mirror image, the right-left case first.

A child with balance 0 (only possible during a removal) gets a SINGLE rotation:
a double rotation there would leave the tree unbalanced the other way.

A rotation re-hangs three subtrees and changes two heights. The LOWER node
(the old root, now a child) must be updated first, because the new root's
height is computed from it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass
from typing import Any, Generic, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...)."""

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


K = TypeVar("K", bound=Comparable)


@dataclass(eq=False)
class _AvlNode(Generic[K]):
    """A node: key, children and the height of the subtree rooted here (leaf = 1)."""

    key: K
    left: _AvlNode[K] | None = None
    right: _AvlNode[K] | None = None
    height: int = 1


def _height(node: _AvlNode[K] | None) -> int:
    """Height of a possibly empty subtree (empty = 0)."""
    return 0 if node is None else node.height


def _balance(node: _AvlNode[K]) -> int:
    """``height(left) - height(right)``; positive means left-heavy."""
    return _height(node.left) - _height(node.right)


def _update_height(node: _AvlNode[K]) -> None:
    """Recompute ``node.height`` from its children (which must already be correct)."""
    node.height = 1 + max(_height(node.left), _height(node.right))


def _rotate_right(node: _AvlNode[K]) -> _AvlNode[K]:
    """Lift the left child above ``node``; return the new subtree root. O(1).

    ::

            node            pivot
            /  \\           /    \\
         pivot  c   ->    a     node
         /  \\                  /  \\
        a    b                 b    c
    """
    pivot = node.left
    assert pivot is not None
    node.left = pivot.right
    pivot.right = node
    _update_height(node)  # node is now BELOW pivot: update it first
    _update_height(pivot)
    return pivot


def _rotate_left(node: _AvlNode[K]) -> _AvlNode[K]:
    """Mirror image of :func:`_rotate_right`: lift the right child. O(1)."""
    pivot = node.right
    assert pivot is not None
    node.right = pivot.left
    pivot.left = node
    _update_height(node)
    _update_height(pivot)
    return pivot


def _rebalance(node: _AvlNode[K]) -> _AvlNode[K]:
    """Restore ``|balance| <= 1`` at ``node`` (children already balanced). O(1)."""
    _update_height(node)
    balance = _balance(node)
    if balance > 1:
        assert node.left is not None
        if _balance(node.left) < 0:  # left-right case: straighten the zig-zag first
            node.left = _rotate_left(node.left)
        return _rotate_right(node)
    if balance < -1:
        assert node.right is not None
        if _balance(node.right) > 0:  # right-left case
            node.right = _rotate_right(node.right)
        return _rotate_left(node)
    return node


class AVLTree(Generic[K]):
    """Self-balancing binary search tree of distinct keys (AVL).

    Invariants: strict BST order; every stored height is correct; every
    ``|balance| <= 1``; ``size`` equals the node count. :meth:`validate` checks
    all of them.

    Complexity: ``insert``, ``remove``, ``contains``, ``min``, ``max`` O(log n);
    ``inorder``, ``preorder``, ``validate`` O(n); ``height``, ``size`` O(1).
    Recursion depth is the height, i.e. O(log n), so recursion is safe here.
    """

    def __init__(self) -> None:
        """Create an empty tree."""
        self._root: _AvlNode[K] | None = None
        self._size = 0

    def insert(self, key: K) -> bool:
        """Insert ``key``. O(log n).

        Returns:
            ``True`` if added, ``False`` if ``key`` was already present (duplicates are rejected).
        """
        self._root, added = self._insert(self._root, key)
        if added:
            self._size += 1
        return added

    def _insert(self, node: _AvlNode[K] | None, key: K) -> tuple[_AvlNode[K], bool]:
        """Insert below ``node`` and return ``(new subtree root, added?)``."""
        if node is None:
            return _AvlNode(key), True
        if key < node.key:
            node.left, added = self._insert(node.left, key)
        elif node.key < key:
            node.right, added = self._insert(node.right, key)
        else:
            return node, False
        return _rebalance(node), added

    def remove(self, key: K) -> bool:
        """Remove ``key``. O(log n).

        A node with two children takes the value of its in-order SUCCESSOR (the
        minimum of its right subtree), and the successor is then removed from
        the right subtree.

        Returns:
            ``True`` if removed, ``False`` if ``key`` was absent.
        """
        self._root, removed = self._remove(self._root, key)
        if removed:
            self._size -= 1
        return removed

    def _remove(self, node: _AvlNode[K] | None, key: K) -> tuple[_AvlNode[K] | None, bool]:
        """Remove ``key`` below ``node`` and return ``(new subtree root, removed?)``."""
        if node is None:
            return None, False
        if key < node.key:
            node.left, removed = self._remove(node.left, key)
        elif node.key < key:
            node.right, removed = self._remove(node.right, key)
        else:
            if node.left is None:
                return node.right, True
            if node.right is None:
                return node.left, True
            successor = node.right
            while successor.left is not None:
                successor = successor.left
            node.key = successor.key
            node.right, removed = self._remove(node.right, successor.key)
        return _rebalance(node), removed

    def contains(self, key: K) -> bool:
        """Return ``True`` if ``key`` is stored. O(log n)."""
        node = self._root
        while node is not None:
            if key < node.key:
                node = node.left
            elif node.key < key:
                node = node.right
            else:
                return True
        return False

    def size(self) -> int:
        """Return the number of keys. O(1)."""
        return self._size

    def height(self) -> int:
        """Return the nodes on the longest root-to-leaf path (empty 0). O(1): stored in the root."""
        return _height(self._root)

    def min(self) -> K:
        """Return the smallest key. O(log n).

        Raises:
            ValueError: if the tree is empty (like ``min([])``).
        """
        if self._root is None:
            raise ValueError("min of empty tree")
        node = self._root
        while node.left is not None:
            node = node.left
        return node.key

    def max(self) -> K:
        """Return the largest key. O(log n).

        Raises:
            ValueError: if the tree is empty.
        """
        if self._root is None:
            raise ValueError("max of empty tree")
        node = self._root
        while node.right is not None:
            node = node.right
        return node.key

    def inorder(self) -> list[K]:
        """Return the keys ascending. O(n)."""
        return list(self._walk(self._root, preorder=False))

    def preorder(self) -> list[K]:
        """Return the keys in preorder (node, left, right): this pins down the exact shape. O(n)."""
        return list(self._walk(self._root, preorder=True))

    def _walk(self, node: _AvlNode[K] | None, preorder: bool) -> Iterator[K]:
        """Yield keys in preorder or inorder."""
        if node is None:
            return
        if preorder:
            yield node.key
        yield from self._walk(node.left, preorder)
        if not preorder:
            yield node.key
        yield from self._walk(node.right, preorder)

    def validate(self) -> bool:
        """Check every AVL invariant: BST order, stored heights, ``|balance| <= 1``, size. O(n)."""

        def check(node: _AvlNode[K] | None, low: K | None, high: K | None) -> int | None:
            """Return the true height of a valid subtree, or ``None`` if anything is wrong."""
            if node is None:
                return 0
            if (low is not None and not low < node.key) or (high is not None and not node.key < high):
                return None
            left = check(node.left, low, node.key)
            right = check(node.right, node.key, high)
            if left is None or right is None or abs(left - right) > 1:
                return None
            if node.height != 1 + max(left, right):
                return None
            return node.height

        return check(self._root, None, None) is not None and len(self.inorder()) == self._size

    def __len__(self) -> int:
        """Support ``len(tree)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view: the preorder (which determines the shape)."""
        return f"AVLTree(preorder={self.preorder()!r})"


def main() -> None:
    """Show the AVL tree staying shallow on sorted input, then the red-black tree.

    Run from ``dsa/python``::

        python3 -m datastructures.balancedtree.avl_tree
    """
    # Imported here so that importing this module never pulls in the variant.
    from datastructures.balancedtree.red_black_tree import RedBlackTree

    print("== AVL tree ==")
    avl: AVLTree[int] = AVLTree()
    # Sorted input is the worst case for a plain BST (height 7); rotations keep this at 3.
    for key in range(1, 8):
        avl.insert(key)
    print(f"insert 1..7 in order -> preorder {avl.preorder()}, height {avl.height()}")
    print(f"inorder() -> {avl.inorder()}, validate() -> {avl.validate()}")
    print(f"insert(4) again -> {avl.insert(4)} (duplicates are ignored)")
    print(f"remove(1), remove(2) -> {avl.remove(1)}, {avl.remove(2)}; preorder {avl.preorder()}")
    print(f"contains(5) -> {avl.contains(5)}, min() -> {avl.min()}, max() -> {avl.max()}")
    try:
        AVLTree[int]().max()
    except ValueError as error:
        print(f"max() on empty tree -> error: {error}")

    print("== Red-black tree ==")
    rb: RedBlackTree[int] = RedBlackTree()
    for key in range(1, 8):
        rb.insert(key)
    print(f"insert 1..7 in order -> height {rb.height()}, black_height() {rb.black_height()}")
    print(f"preorder_colors() -> {rb.preorder_colors()}")
    print(f"remove(4) -> {rb.remove(4)}, inorder {rb.inorder()}, validate() -> {rb.validate()}")
    print(f"remove(42) -> {rb.remove(42)} (absent keys are not an error)")


if __name__ == "__main__":
    main()
