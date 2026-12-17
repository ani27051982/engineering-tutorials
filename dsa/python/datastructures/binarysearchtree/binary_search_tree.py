"""An unbalanced binary search tree (BST) of integers.

Every operation here is written with loops rather than recursion. An
unbalanced BST built from sorted input degenerates into a linked list of
height n, and a recursive walk would then need n stack frames; CPython stops at
about 1000. The iterative versions behave identically on small trees and keep
working on degenerate ones (see the named regression test).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass


@dataclass
class _Node:
    """A tree node. ``left`` holds smaller keys, ``right`` larger ones."""

    key: int
    left: _Node | None = None
    right: _Node | None = None


class BinarySearchTree:
    """Unbalanced BST storing distinct integers.

    BST invariant: for every node, all keys in ``left`` are smaller than ``key``
    and all keys in ``right`` are larger. Duplicates are rejected.

    Complexity, with ``h`` the height: ``insert``, ``contains``, ``remove``,
    ``min``, ``max`` O(h), which is O(log n) on a balanced tree and O(n) in the
    worst case (sorted inserts). ``height``, ``inorder``, ``preorder`` O(n).
    ``size`` O(1).
    """

    def __init__(self) -> None:
        """Create an empty tree."""
        self._root: _Node | None = None
        self._size = 0

    def size(self) -> int:
        """Return the number of keys. O(1)."""
        return self._size

    def insert(self, key: int) -> bool:
        """Insert ``key``. O(h).

        Returns:
            ``True`` if inserted, ``False`` if ``key`` was already present.
        """
        if self._root is None:
            self._root = _Node(key)
            self._size = 1
            return True
        node = self._root
        while True:
            if key == node.key:
                return False
            if key < node.key:
                if node.left is None:
                    node.left = _Node(key)
                    break
                node = node.left
            else:
                if node.right is None:
                    node.right = _Node(key)
                    break
                node = node.right
        self._size += 1
        return True

    def contains(self, key: int) -> bool:
        """Return ``True`` if ``key`` is in the tree. O(h)."""
        node = self._root
        while node is not None:
            if key == node.key:
                return True
            node = node.left if key < node.key else node.right
        return False

    def remove(self, key: int) -> bool:
        """Remove ``key`` if present. O(h).

        Three cases:

        1. leaf: just unlink it;
        2. one child: link the parent straight to that child;
        3. two children: copy the *in-order successor* (smallest key of the
           right subtree) into this node, then unlink the successor, which has
           no left child and therefore falls into case 1 or 2.

        Returns:
            ``True`` if a key was removed, ``False`` if it was not found.
        """
        parent: _Node | None = None
        node = self._root
        while node is not None and node.key != key:
            parent = node
            node = node.left if key < node.key else node.right
        if node is None:
            return False

        if node.left is not None and node.right is not None:
            # Case 3: find the successor and its parent, copy its key up.
            succ_parent = node
            succ = node.right
            while succ.left is not None:
                succ_parent = succ
                succ = succ.left
            node.key = succ.key
            # Now delete the successor node instead (it has no left child).
            parent, node = succ_parent, succ

        # Cases 1 and 2: node has at most one child.
        child = node.left if node.left is not None else node.right
        if parent is None:
            self._root = child
        elif parent.left is node:
            parent.left = child
        else:
            parent.right = child
        self._size -= 1
        return True

    def min(self) -> int:
        """Return the smallest key (leftmost node). O(h).

        Raises:
            ValueError: if the tree is empty (mirrors the built-in ``min([])``).
        """
        if self._root is None:
            raise ValueError("min() of empty tree")
        node = self._root
        while node.left is not None:
            node = node.left
        return node.key

    def max(self) -> int:
        """Return the largest key (rightmost node). O(h).

        Raises:
            ValueError: if the tree is empty.
        """
        if self._root is None:
            raise ValueError("max() of empty tree")
        node = self._root
        while node.right is not None:
            node = node.right
        return node.key

    def height(self) -> int:
        """Return the number of nodes on the longest root-to-leaf path (empty tree = 0). O(n).

        Counted level by level (breadth-first) so it needs no recursion.
        """
        level = [self._root] if self._root is not None else []
        depth = 0
        while level:
            depth += 1
            level = [c for n in level for c in (n.left, n.right) if c is not None]
        return depth

    def inorder(self) -> list[int]:
        """Return keys in ascending order (left, node, right). O(n)."""
        return list(self._iter_inorder())

    def preorder(self) -> list[int]:
        """Return keys in pre-order (node, left, right). O(n).

        Pre-order is the order to re-insert keys in to rebuild the same shape.
        """
        out: list[int] = []
        stack = [self._root] if self._root is not None else []
        while stack:
            node = stack.pop()
            out.append(node.key)
            # Push right first so left is popped (visited) first.
            if node.right is not None:
                stack.append(node.right)
            if node.left is not None:
                stack.append(node.left)
        return out

    def __iter__(self) -> Iterator[int]:
        """Iterate keys in ascending order."""
        return self._iter_inorder()

    def __len__(self) -> int:
        """Support ``len(tree)``."""
        return self._size

    def __contains__(self, key: object) -> bool:
        """Support ``key in tree``."""
        return isinstance(key, int) and self.contains(key)

    def _iter_inorder(self) -> Iterator[int]:
        """In-order walk with an explicit stack instead of recursion."""
        stack: list[_Node] = []
        node = self._root
        while stack or node is not None:
            while node is not None:  # dive left, remembering the path
                stack.append(node)
                node = node.left
            node = stack.pop()
            yield node.key
            node = node.right


def main() -> None:
    """Show inserts, lookups, traversals and the three removal cases of the BST.

    Run from ``dsa/python``::

        python3 -m datastructures.binarysearchtree.binary_search_tree
    """
    print("== Binary search tree ==")
    tree = BinarySearchTree()
    keys = [50, 30, 70, 20, 40, 60, 80]
    for key in keys:
        tree.insert(key)
    print(f"insert {keys} -> size {tree.size()}, height {tree.height()}")
    # Inorder of a BST is always sorted; preorder shows the actual shape.
    print(f"inorder() -> {tree.inorder()}")
    print(f"preorder() -> {tree.preorder()}")
    print(f"insert(40) again -> {tree.insert(40)} (duplicates are ignored)")
    print(f"contains(60) -> {tree.contains(60)}, contains(65) -> {tree.contains(65)}")
    print(f"min() -> {tree.min()}, max() -> {tree.max()}")
    print(f"remove(20) (leaf) -> {tree.remove(20)}, inorder {tree.inorder()}")
    print(f"remove(30) (one child) -> {tree.remove(30)}, inorder {tree.inorder()}")
    # Two children: the in-order successor (smallest key on the right) takes its place.
    print(f"remove(50) (two children, the root) -> {tree.remove(50)}, preorder {tree.preorder()}")
    # Edge case: sorted input builds a degenerate, list-shaped tree.
    chain = BinarySearchTree()
    for key in range(1, 6):
        chain.insert(key)
    print(f"insert 1..5 in order -> height {chain.height()} (a linked list in disguise)")
    try:
        BinarySearchTree().min()
    except ValueError as error:
        print(f"min() on empty tree -> error: {error}")


if __name__ == "__main__":
    main()
