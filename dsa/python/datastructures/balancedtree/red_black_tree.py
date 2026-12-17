"""Red-black tree, following CLRS (Introduction to Algorithms, chapter 13) literally.

Every node is red or black, and:

1. the root is black;
2. every leaf (the shared sentinel ``nil``) is black;
3. a red node has no red child;
4. every path from a node down to a nil leaf passes the same number of black
   nodes (its *black height*).

Rules 3 and 4 together mean the longest path is at most twice the shortest, so
``height <= 2 * log2(n + 1)`` and every operation is O(log n). Red-black trees
balance less strictly than AVL trees but need fewer rotations per update
(at most 2 per insert, 3 per delete), which is why language libraries (Java's
``TreeMap``, C++'s ``std::map``) use them.

The sentinel ``nil`` is a real black node shared by all leaves and by the
root's parent. It lets the code read ``x.color`` and ``x.parent`` even when
``x`` is "no node", which the delete fix-up relies on: when the removed node
had no children, ``x`` is nil and we still need ``x.parent`` to find the sibling.

Left-leaning red-black trees produce different shapes; the shared fixtures
compare exact shapes and colours, so this is the classic CLRS variant.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from typing import Any, Generic, Protocol, TypeVar

RED = "R"
BLACK = "B"


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...)."""

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


K = TypeVar("K", bound=Comparable)


class _RbNode(Generic[K]):
    """A node with a colour and a parent link. The sentinel uses the same class."""

    __slots__ = ("key", "color", "left", "right", "parent")

    def __init__(self, key: K | None, color: str, nil: _RbNode[K] | None = None) -> None:
        """Create a node whose links all point at ``nil`` (or at itself, for the sentinel)."""
        self.key: K | None = key
        self.color = color
        link = self if nil is None else nil
        self.left: _RbNode[K] = link
        self.right: _RbNode[K] = link
        self.parent: _RbNode[K] = link


class RedBlackTree(Generic[K]):
    """Red-black tree of distinct keys (CLRS insert/delete with fix-ups).

    Complexity: ``insert``, ``remove``, ``contains``, ``min``, ``max`` O(log n);
    ``inorder``, ``preorder_colors``, ``height``, ``validate`` O(n);
    ``black_height`` O(log n); ``size`` O(1).
    """

    def __init__(self) -> None:
        """Create an empty tree: the root is the sentinel."""
        self._nil: _RbNode[K] = _RbNode(None, BLACK)
        self._root: _RbNode[K] = self._nil
        self._size = 0

    # ------------------------------------------------------------ rotations
    def _rotate_left(self, x: _RbNode[K]) -> None:
        """CLRS LEFT-ROTATE: lift ``x.right`` above ``x``, fixing all parent links. O(1)."""
        y = x.right
        x.right = y.left
        if y.left is not self._nil:
            y.left.parent = x
        y.parent = x.parent
        if x.parent is self._nil:
            self._root = y
        elif x is x.parent.left:
            x.parent.left = y
        else:
            x.parent.right = y
        y.left = x
        x.parent = y

    def _rotate_right(self, x: _RbNode[K]) -> None:
        """Mirror image of :meth:`_rotate_left`: lift ``x.left`` above ``x``. O(1)."""
        y = x.left
        x.left = y.right
        if y.right is not self._nil:
            y.right.parent = x
        y.parent = x.parent
        if x.parent is self._nil:
            self._root = y
        elif x is x.parent.right:
            x.parent.right = y
        else:
            x.parent.left = y
        y.right = x
        x.parent = y

    # --------------------------------------------------------------- insert
    def insert(self, key: K) -> bool:
        """CLRS RB-INSERT: BST insert of a RED node, then RB-INSERT-FIXUP. O(log n).

        Returns:
            ``True`` if added, ``False`` for a duplicate.
        """
        parent = self._nil
        node = self._root
        while node is not self._nil:
            parent = node
            if key < node.key:
                node = node.left
            elif node.key < key:  # type: ignore[operator]
                node = node.right
            else:
                return False
        z = _RbNode(key, RED, self._nil)
        z.parent = parent
        if parent is self._nil:
            self._root = z
        elif key < parent.key:
            parent.left = z
        else:
            parent.right = z
        self._size += 1
        self._insert_fixup(z)
        return True

    def _insert_fixup(self, z: _RbNode[K]) -> None:
        """Repair a red-red violation between ``z`` and its parent.

        * Case 1, uncle red: recolour parent and uncle black, grandparent red,
          and continue from the grandparent.
        * Case 2, uncle black and ``z`` an inner child: rotate at the parent so
          ``z`` becomes an outer child (falls into case 3).
        * Case 3, uncle black and ``z`` an outer child: parent black,
          grandparent red, rotate at the grandparent.

        Finally the root is coloured black (case 1 may have made it red).
        """
        while z.parent.color == RED:
            grand = z.parent.parent
            if z.parent is grand.left:
                uncle = grand.right
                if uncle.color == RED:
                    z.parent.color = BLACK
                    uncle.color = BLACK
                    grand.color = RED
                    z = grand
                else:
                    if z is z.parent.right:
                        z = z.parent
                        self._rotate_left(z)
                    z.parent.color = BLACK
                    z.parent.parent.color = RED
                    self._rotate_right(z.parent.parent)
            else:
                uncle = grand.left
                if uncle.color == RED:
                    z.parent.color = BLACK
                    uncle.color = BLACK
                    grand.color = RED
                    z = grand
                else:
                    if z is z.parent.left:
                        z = z.parent
                        self._rotate_right(z)
                    z.parent.color = BLACK
                    z.parent.parent.color = RED
                    self._rotate_left(z.parent.parent)
        self._root.color = BLACK

    # --------------------------------------------------------------- delete
    def _transplant(self, u: _RbNode[K], v: _RbNode[K]) -> None:
        """Replace the subtree at ``u`` with the one at ``v`` (``v`` may be nil). O(1)."""
        if u.parent is self._nil:
            self._root = v
        elif u is u.parent.left:
            u.parent.left = v
        else:
            u.parent.right = v
        v.parent = u.parent  # also on the sentinel: the fix-up reads nil.parent

    def remove(self, key: K) -> bool:
        """CLRS RB-DELETE, then RB-DELETE-FIXUP if a black node left the tree. O(log n).

        With two children the in-order SUCCESSOR ``y`` takes ``z``'s place and
        ``z``'s colour; the colour that disappears is ``y``'s original one.

        Returns:
            ``True`` if removed, ``False`` if absent.
        """
        z = self._find(key)
        if z is self._nil:
            return False
        y = z
        removed_color = y.color
        if z.left is self._nil:
            x = z.right
            self._transplant(z, z.right)
        elif z.right is self._nil:
            x = z.left
            self._transplant(z, z.left)
        else:
            y = self._minimum(z.right)
            removed_color = y.color
            x = y.right
            if y.parent is z:
                x.parent = y  # x may be nil: remember where it hangs
            else:
                self._transplant(y, y.right)
                y.right = z.right
                y.right.parent = y
            self._transplant(z, y)
            y.left = z.left
            y.left.parent = y
            y.color = z.color
        self._size -= 1
        if removed_color == BLACK:
            self._delete_fixup(x)
        return True

    def _delete_fixup(self, x: _RbNode[K]) -> None:
        """Give ``x`` its "extra black" back to the tree (CLRS's four cases and mirrors).

        * Case 1, sibling ``w`` red: recolour and rotate at the parent so the
          sibling becomes black (then case 2, 3 or 4).
        * Case 2, ``w`` black with two black children: colour ``w`` red and move
          the extra black up to the parent.
        * Case 3, ``w`` black, near nephew red, far nephew black: rotate at ``w``
          so the red nephew becomes the far one (then case 4).
        * Case 4, ``w`` black, far nephew red: rotate at the parent and recolour;
          the extra black is absorbed and the loop ends.
        """
        while x is not self._root and x.color == BLACK:
            parent = x.parent  # valid even when x is nil (set by _transplant)
            if x is parent.left:
                w = parent.right
                if w.color == RED:
                    w.color = BLACK
                    parent.color = RED
                    self._rotate_left(parent)
                    w = parent.right
                if w.left.color == BLACK and w.right.color == BLACK:
                    w.color = RED
                    x = parent
                else:
                    if w.right.color == BLACK:
                        w.left.color = BLACK
                        w.color = RED
                        self._rotate_right(w)
                        w = parent.right
                    w.color = parent.color
                    parent.color = BLACK
                    w.right.color = BLACK
                    self._rotate_left(parent)
                    x = self._root
            else:
                w = parent.left
                if w.color == RED:
                    w.color = BLACK
                    parent.color = RED
                    self._rotate_right(parent)
                    w = parent.left
                if w.right.color == BLACK and w.left.color == BLACK:
                    w.color = RED
                    x = parent
                else:
                    if w.left.color == BLACK:
                        w.right.color = BLACK
                        w.color = RED
                        self._rotate_left(w)
                        w = parent.left
                    w.color = parent.color
                    parent.color = BLACK
                    w.left.color = BLACK
                    self._rotate_right(parent)
                    x = self._root
        x.color = BLACK

    # -------------------------------------------------------------- queries
    def _find(self, key: K) -> _RbNode[K]:
        """Return the node holding ``key``, or the sentinel."""
        node = self._root
        while node is not self._nil:
            if key < node.key:
                node = node.left
            elif node.key < key:  # type: ignore[operator]
                node = node.right
            else:
                return node
        return self._nil

    def _minimum(self, node: _RbNode[K]) -> _RbNode[K]:
        """Leftmost node of a non-empty subtree."""
        while node.left is not self._nil:
            node = node.left
        return node

    def contains(self, key: K) -> bool:
        """Return ``True`` if ``key`` is stored. O(log n)."""
        return self._find(key) is not self._nil

    def size(self) -> int:
        """Return the number of keys. O(1)."""
        return self._size

    def height(self) -> int:
        """Return the nodes on the longest root-to-leaf path (empty 0). O(n)."""

        def depth(node: _RbNode[K]) -> int:
            if node is self._nil:
                return 0
            return 1 + max(depth(node.left), depth(node.right))

        return depth(self._root)

    def black_height(self) -> int:
        """Return the black nodes from the root down to a nil leaf (root included, nil excluded). O(log n).

        Every path has the same count in a valid tree, so following the left
        spine is enough. Empty tree 0, single node 1.
        """
        count = 0
        node = self._root
        while node is not self._nil:
            if node.color == BLACK:
                count += 1
            node = node.left
        return count

    def min(self) -> K:
        """Return the smallest key. O(log n).

        Raises:
            ValueError: if the tree is empty.
        """
        if self._root is self._nil:
            raise ValueError("min of empty tree")
        return self._minimum(self._root).key  # type: ignore[return-value]

    def max(self) -> K:
        """Return the largest key. O(log n).

        Raises:
            ValueError: if the tree is empty.
        """
        if self._root is self._nil:
            raise ValueError("max of empty tree")
        node = self._root
        while node.right is not self._nil:
            node = node.right
        return node.key  # type: ignore[return-value]

    def inorder(self) -> list[K]:
        """Return the keys ascending. O(n)."""
        return [node.key for node in self._nodes(preorder=False)]  # type: ignore[misc]

    def preorder_colors(self) -> list[list[K | str]]:
        """Return the preorder as ``[[key, "R" or "B"], ...]``: the exact shape and colouring. O(n)."""
        return [[node.key, node.color] for node in self._nodes(preorder=True)]  # type: ignore[list-item]

    def _nodes(self, preorder: bool) -> Iterator[_RbNode[K]]:
        """Yield the real nodes in preorder or inorder (recursion depth O(log n))."""

        def walk(node: _RbNode[K]) -> Iterator[_RbNode[K]]:
            if node is self._nil:
                return
            if preorder:
                yield node
            yield from walk(node.left)
            if not preorder:
                yield node
            yield from walk(node.right)

        return walk(self._root)

    def validate(self) -> bool:
        """Check every red-black invariant, BST order, parent links and the size. O(n)."""
        if self._root.color != BLACK or self._root.parent is not self._nil:
            return False
        count = 0

        def check(node: _RbNode[K], low: K | None, high: K | None) -> int | None:
            """Return the black height of a valid subtree, or ``None``."""
            nonlocal count
            if node is self._nil:
                return 0
            count += 1
            key = node.key
            assert key is not None
            if (low is not None and not low < key) or (high is not None and not key < high):
                return None
            if node.color == RED and RED in (node.left.color, node.right.color):
                return None
            for child in (node.left, node.right):
                if child is not self._nil and child.parent is not node:
                    return None
            left = check(node.left, low, key)
            right = check(node.right, key, high)
            if left is None or right is None or left != right:
                return None
            return left + (1 if node.color == BLACK else 0)

        return check(self._root, None, None) is not None and count == self._size

    def __len__(self) -> int:
        """Support ``len(tree)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view: preorder with colours."""
        return f"RedBlackTree({self.preorder_colors()!r})"
