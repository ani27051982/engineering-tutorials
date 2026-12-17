"""Flyweight: share the heavy, repeated part of many objects.

A forest has thousands of trees but only a handful of kinds. The part every
oak has in common (name, color, texture: the **intrinsic** state) lives in one
immutable :class:`TreeType`. Each :class:`Tree` keeps only what is unique to
it (x, y: the **extrinsic** state) plus a reference to its type.

:class:`TreeFactory` is the gatekeeper: it hands out an existing ``TreeType``
for a known combination and creates one only for a new combination. Without
the factory, callers would construct duplicates and the sharing would be lost.

:meth:`Forest.memory_estimate` turns the saving into numbers with a simple,
deterministic cost model (see ``designpatterns/contracts/gof1.md``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

#: Bytes for the two coordinates a tree stores (8 each).
COORDINATE_BYTES = 16
#: Bytes for the reference a tree keeps to its shared type.
REFERENCE_BYTES = 8


@dataclass(frozen=True)
class TreeType:
    """The flyweight: intrinsic state shared by every tree of one kind.

    Frozen on purpose: a shared object that one tree could change would
    change every tree of that kind.
    """

    name: str
    color: str
    texture: str

    def draw(self, x: int, y: int) -> str:
        """Render a tree of this type at ``(x, y)``, e.g. ``"Oak [green, rough] at (1, 2)"``."""
        return f"{self.name} [{self.color}, {self.texture}] at ({x}, {y})"

    def intrinsic_bytes(self) -> int:
        """Size of the shared data in the cost model: the three field lengths."""
        return len(self.name) + len(self.color) + len(self.texture)


class TreeFactory:
    """Creates each distinct :class:`TreeType` once and then reuses it."""

    def __init__(self) -> None:
        """Start with an empty cache."""
        # A tuple key keeps the three fields apart. A concatenated key such as
        # name + color + texture would merge ("ab", "c", "d") and ("a", "bc", "d").
        self._types: dict[tuple[str, str, str], TreeType] = {}

    def get_tree_type(self, name: str, color: str, texture: str) -> TreeType:
        """Return the shared type for this combination, creating it on first use.

        Raises:
            ValueError: if any field is blank. Checked before the cache is
                touched, so a rejected call leaves no type behind.
        """
        for label, value in (("name", name), ("color", color), ("texture", texture)):
            if not value.strip():
                raise ValueError(f"tree {label} must not be blank")
        key = (name, color, texture)
        if key not in self._types:
            self._types[key] = TreeType(name, color, texture)
        return self._types[key]

    def type_count(self) -> int:
        """How many distinct types have been created."""
        return len(self._types)

    def types(self) -> list[TreeType]:
        """The created types, in creation order."""
        return list(self._types.values())


@dataclass(frozen=True)
class Tree:
    """A context object: extrinsic state plus a reference to the shared type."""

    x: int
    y: int
    type: TreeType

    def draw(self) -> str:
        """Delegate to the shared type with this tree's own position."""
        return self.type.draw(self.x, self.y)


@dataclass(frozen=True)
class MemoryEstimate:
    """Result of :meth:`Forest.memory_estimate`, in bytes of the cost model."""

    with_flyweight: int
    without_flyweight: int

    @property
    def saved(self) -> int:
        """``without_flyweight - with_flyweight``; negative while there is little sharing."""
        return self.without_flyweight - self.with_flyweight


class Forest:
    """The client: plants trees through a :class:`TreeFactory`."""

    def __init__(self, factory: TreeFactory | None = None) -> None:
        """Use ``factory`` (possibly shared with other forests) or a new one."""
        self._factory = factory if factory is not None else TreeFactory()
        self._trees: list[Tree] = []

    @property
    def factory(self) -> TreeFactory:
        """The factory this forest gets its types from."""
        return self._factory

    def plant_tree(self, x: int, y: int, name: str, color: str, texture: str) -> Tree:
        """Plant a tree at ``(x, y)``; ``ValueError`` for a blank field (nothing planted)."""
        tree = Tree(x, y, self._factory.get_tree_type(name, color, texture))
        self._trees.append(tree)
        return tree

    def tree_count(self) -> int:
        """Number of trees planted."""
        return len(self._trees)

    def type_count(self) -> int:
        """Number of distinct types in the factory (shared factories count every forest's types)."""
        return self._factory.type_count()

    def draw(self) -> list[str]:
        """One line per tree, in planting order."""
        return [tree.draw() for tree in self._trees]

    def memory_estimate(self) -> MemoryEstimate:
        """Compare the cost model with and without sharing.

        With the flyweight each tree costs its coordinates plus one reference,
        and each type's data is stored once. Without it every tree carries its
        own copy of the type's data.
        """
        per_tree = COORDINATE_BYTES + REFERENCE_BYTES
        shared = sum(t.intrinsic_bytes() for t in self._factory.types())
        with_flyweight = len(self._trees) * per_tree + shared
        without = sum(COORDINATE_BYTES + tree.type.intrinsic_bytes() for tree in self._trees)
        return MemoryEstimate(with_flyweight, without)


def main() -> None:
    """Demo: many trees share a few ``TreeType`` objects; the memory estimate shows the saving.

    Run from ``designpatterns/python``::

        python3 -m structural.flyweight.forest
    """
    print("== Flyweight (forest) ==")
    forest = Forest()
    first = forest.plant_tree(1, 2, "Oak", "green", "rough")
    second = forest.plant_tree(5, 9, "Oak", "green", "rough")
    forest.plant_tree(3, 3, "Birch", "white", "smooth")
    print(f"plant 2 oaks and 1 birch -> {forest.tree_count()} trees, {forest.type_count()} types")
    # Both oaks point at the very same TreeType object: that is the sharing.
    print(f"oaks share one type object -> {first.type is second.type}")
    for line in forest.draw():
        print(f"  {line}")
    # With only 3 trees the shared types cost more than they save (a negative saving).
    small = forest.memory_estimate()
    print(f"memory estimate (3 trees) -> with {small.with_flyweight} B, without {small.without_flyweight} B")
    print(f"  saved {small.saved} B")
    for i in range(97):
        forest.plant_tree(i, i * 2, "Oak", "green", "rough")
    big = forest.memory_estimate()
    print(f"after 97 more oaks -> {forest.tree_count()} trees, {forest.type_count()} types")
    print(f"memory estimate (100 trees) -> with {big.with_flyweight} B, without {big.without_flyweight} B")
    print(f"  saved {big.saved} B")
    try:
        forest.plant_tree(0, 0, "Pine", " ", "needles")
    except ValueError as exc:
        print(f"plant_tree with a blank color -> error: {exc} ({forest.type_count()} types, nothing planted)")


if __name__ == "__main__":
    main()
