"""A plain (unordered) binary tree and the classic ways to walk it.

Unlike the binary SEARCH tree lesson, values here are in no particular order:
the shape is whatever you build. That makes the tree the right playground for
traversals, which are the backbone of almost every tree algorithm.

The tree is built from a LeetCode-style level-order list such as
``[1, 2, 3, None, 4]``:

* entry 0 is the root (an empty list, or ``None`` as entry 0, gives an empty tree);
* every created node, taken in FIFO (breadth-first) order, consumes the next
  two entries as its left and right child, ``None`` meaning "no child";
* ``None`` entries create no node, so they take NO children of their own;
* missing trailing entries count as ``None``; entries left over once no node is
  waiting for children must all be ``None``, otherwise the list is invalid.

Traversals (``1`` with children ``2`` and ``3``):

* preorder  (node, left, right): ``1 2 3``
* inorder   (left, node, right): ``2 1 3``
* postorder (left, right, node): ``2 3 1``
* level order (top-down, left to right per level): ``[[1], [2, 3]]``

Each depth-first traversal comes twice: the recursive version, which mirrors
the definition, and an iterative one with an explicit stack, which is what you
need in Python for deep trees (CPython stops at about 1000 nested calls).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from collections.abc import Sequence
from dataclasses import dataclass
from typing import Generic, TypeVar

T = TypeVar("T")


@dataclass(eq=False)
class _TreeNode(Generic[T]):
    """A node: a value and optional left/right children."""

    value: T
    left: _TreeNode[T] | None = None
    right: _TreeNode[T] | None = None


class BinaryTree(Generic[T]):
    """Binary tree built from a level-order list with ``None`` holes.

    Complexity: every operation is O(n) time. Depth-first traversals use O(h)
    extra space (call stack or explicit stack, h = height), ``level_order`` uses
    O(w) (w = widest level).
    """

    def __init__(self, level_order: Sequence[T | None] = ()) -> None:
        """Build the tree from a level-order list (see the module docstring). O(n).

        Raises:
            ValueError: if a non-``None`` entry is left over with no parent
                waiting for it, e.g. ``[1, None, None, 5]`` or ``[None, 1]``.
        """
        self._root: _TreeNode[T] | None = None
        values = list(level_order)
        index = 1
        if values and values[0] is not None:
            self._root = _TreeNode(values[0])
            waiting: deque[_TreeNode[T]] = deque([self._root])
            # Only REAL nodes join the queue: a None entry takes no children.
            while waiting and index < len(values):
                parent = waiting.popleft()
                for side in ("left", "right"):
                    if index >= len(values):
                        break
                    value = values[index]
                    index += 1
                    if value is not None:
                        child = _TreeNode(value)
                        setattr(parent, side, child)
                        waiting.append(child)
        if any(value is not None for value in values[index:]):
            raise ValueError("level-order list has a value without a parent")

    # ------------------------------------------------------------- measures
    def size(self) -> int:
        """Return the number of nodes. O(n)."""
        return len(self.preorder_iterative())

    def height(self) -> int:
        """Return the number of nodes on the longest root-to-leaf path (empty 0, one node 1). O(n).

        Counted level by level, so no recursion is needed.
        """
        return len(self.level_order())

    # ------------------------------------------------- recursive traversals
    def preorder(self) -> list[T]:
        """Return values in preorder (node, left, right), recursively. O(n), O(h) stack."""
        out: list[T] = []

        def visit(node: _TreeNode[T] | None) -> None:
            if node is None:
                return
            out.append(node.value)
            visit(node.left)
            visit(node.right)

        visit(self._root)
        return out

    def inorder(self) -> list[T]:
        """Return values in inorder (left, node, right), recursively. O(n), O(h) stack."""
        out: list[T] = []

        def visit(node: _TreeNode[T] | None) -> None:
            if node is None:
                return
            visit(node.left)
            out.append(node.value)
            visit(node.right)

        visit(self._root)
        return out

    def postorder(self) -> list[T]:
        """Return values in postorder (left, right, node), recursively. O(n), O(h) stack."""
        out: list[T] = []

        def visit(node: _TreeNode[T] | None) -> None:
            if node is None:
                return
            visit(node.left)
            visit(node.right)
            out.append(node.value)

        visit(self._root)
        return out

    # ------------------------------------------------- iterative traversals
    def preorder_iterative(self) -> list[T]:
        """Preorder with an explicit stack. O(n), O(h) extra space.

        Push the RIGHT child before the left one, so the left one is popped first.
        """
        out: list[T] = []
        stack = [self._root] if self._root is not None else []
        while stack:
            node = stack.pop()
            out.append(node.value)
            if node.right is not None:
                stack.append(node.right)
            if node.left is not None:
                stack.append(node.left)
        return out

    def inorder_iterative(self) -> list[T]:
        """Inorder with an explicit stack. O(n), O(h) extra space.

        Slide down the left spine pushing every node; pop one, emit it, then do
        the same from its right child.
        """
        out: list[T] = []
        stack: list[_TreeNode[T]] = []
        node = self._root
        while stack or node is not None:
            while node is not None:
                stack.append(node)
                node = node.left
            node = stack.pop()
            out.append(node.value)
            node = node.right
        return out

    def postorder_iterative(self) -> list[T]:
        """Postorder with ONE explicit stack. O(n), O(h) extra space.

        A node may be emitted only after its right subtree. When the node on top
        of the stack has an unvisited right child we descend there first; we
        know the right subtree is done when the node emitted last is that right
        child. (Emitting the parent as soon as its left subtree is done is the
        classic bug: it puts the parent before its right subtree.)
        """
        out: list[T] = []
        stack: list[_TreeNode[T]] = []
        last_emitted: _TreeNode[T] | None = None
        node = self._root
        while stack or node is not None:
            while node is not None:
                stack.append(node)
                node = node.left
            top = stack[-1]
            if top.right is not None and top.right is not last_emitted:
                node = top.right  # right subtree not done yet: walk into it
            else:
                stack.pop()
                out.append(top.value)
                last_emitted = top
        return out

    def level_order(self) -> list[list[T]]:
        """Return the levels top-down, each left to right: ``[[1], [2, 3], [4]]``. O(n), O(w) space."""
        levels: list[list[T]] = []
        current = [self._root] if self._root is not None else []
        while current:
            levels.append([node.value for node in current])
            current = [child for node in current for child in (node.left, node.right) if child is not None]
        return levels

    # ------------------------------------------------------------ reshaping
    def mirror(self) -> None:
        """Swap the left and right child of every node, in place. O(n)."""
        stack = [self._root] if self._root is not None else []
        while stack:
            node = stack.pop()
            node.left, node.right = node.right, node.left
            stack.extend(child for child in (node.left, node.right) if child is not None)

    def to_level_order(self) -> list[T | None]:
        """Return the level-order list that rebuilds this exact tree (inverse of the constructor). O(n).

        Breadth-first: emit each node's value, and ``None`` for each missing
        child of an existing node; trailing ``None`` entries are dropped.
        """
        out: list[T | None] = []
        if self._root is None:
            return out
        out.append(self._root.value)
        queue: deque[_TreeNode[T]] = deque([self._root])
        while queue:
            node = queue.popleft()
            for child in (node.left, node.right):
                if child is None:
                    out.append(None)
                else:
                    out.append(child.value)
                    queue.append(child)
        while out and out[-1] is None:
            out.pop()
        return out

    # ------------------------------------------------------------------ LCA
    def lca(self, a: T, b: T) -> T:
        """Return the value of the lowest common ancestor of ``a`` and ``b``. O(n).

        A node is its own ancestor: ``lca(x, x) == x`` and ``lca(parent, child)
        == parent``. Each value is located by its FIRST occurrence in preorder.
        We record the root-to-node path of both and return the last node the two
        paths share.

        Raises:
            KeyError: if ``a`` or ``b`` is not in the tree. (The popular
                recursive LCA silently returns the node it DID find; that is
                wrong here.)
        """
        path_a = self._path_to(a)
        path_b = self._path_to(b)
        common = path_a[0]
        for node_a, node_b in zip(path_a, path_b):
            if node_a is not node_b:
                break
            common = node_a
        return common.value

    def _path_to(self, target: T) -> list[_TreeNode[T]]:
        """Return the root-to-node path of the first preorder occurrence of ``target``.

        Raises:
            KeyError: if ``target`` is absent.
        """
        # Iterative preorder that remembers every node's parent (keyed by
        # identity: values may repeat), then walks back up from the match.
        parent: dict[int, _TreeNode[T] | None] = {}
        stack: list[_TreeNode[T]] = []
        if self._root is not None:
            stack.append(self._root)
            parent[id(self._root)] = None
        while stack:
            node = stack.pop()
            if node.value == target:
                path: list[_TreeNode[T]] = []
                walk: _TreeNode[T] | None = node
                while walk is not None:
                    path.append(walk)
                    walk = parent[id(walk)]
                path.reverse()
                return path
            for child in (node.right, node.left):  # right first so left is popped first
                if child is not None:
                    parent[id(child)] = node
                    stack.append(child)
        raise KeyError(target)

    def __repr__(self) -> str:
        """Debug view: the level-order list."""
        return f"BinaryTree({self.to_level_order()!r})"


def main() -> None:
    """Build a tree from a level-order list and walk it every classic way.

    Run from ``dsa/python``::

        python3 -m datastructures.binarytree.binary_tree
    """
    print("== Binary tree ==")
    #        1
    #       / \
    #      2   3
    #     / \    \
    #    4   5    6
    tree: BinaryTree[int] = BinaryTree([1, 2, 3, 4, 5, None, 6])
    print(f"build from [1, 2, 3, 4, 5, None, 6] -> size {tree.size()}, height {tree.height()}")
    print(f"preorder() -> {tree.preorder()}")
    print(f"inorder() -> {tree.inorder()}")
    print(f"postorder() -> {tree.postorder()}")
    # The explicit-stack versions must agree with the recursive ones.
    print(f"postorder_iterative() -> {tree.postorder_iterative()}")
    print(f"level_order() -> {tree.level_order()}")
    print(f"lca(4, 5) -> {tree.lca(4, 5)}, lca(4, 6) -> {tree.lca(4, 6)}")
    tree.mirror()
    print(f"mirror() -> to_level_order() {tree.to_level_order()}")
    empty: BinaryTree[int] = BinaryTree([])
    print(
        f"empty tree -> size {empty.size()}, height {empty.height()}, level_order() {empty.level_order()}"
    )
    try:
        tree.lca(4, 99)
    except KeyError as error:
        print(f"lca(4, 99) -> error: value {error} is not in the tree")
    try:
        BinaryTree([1, None, None, 7])
    except ValueError as error:
        print(f"build from [1, None, None, 7] -> error: {error}")


if __name__ == "__main__":
    main()
