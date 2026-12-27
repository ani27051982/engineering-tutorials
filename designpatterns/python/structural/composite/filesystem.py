"""Composite: treat single objects and whole trees of objects the same way.

A :class:`File` (a leaf) and a :class:`Directory` (a composite that holds
other nodes) implement one :class:`Node` interface. Asking for ``size()``,
``file_count()``, a search or a listing works on either, and a directory
answers by asking its children: the recursion *is* the pattern.

This lesson uses the "transparent" variant: ``add`` is part of ``Node``, so
callers need no type checks, and a file refuses it at run time.

Tree rules (all checked by ``Directory.add``, which changes nothing on failure):

* a directory cannot contain itself, directly or through a descendant;
* a node has at most one parent;
* names are unique inside one directory.

Children are always visited in ordinal name order (``sorted`` on ``str``
compares code points, never the locale), so listings are deterministic in
every language. See ``designpatterns/contracts/gof1.md``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod


class TreeError(ValueError):
    """A structural rule was broken: a cycle, a second parent or a duplicate name."""


def _check_name(name: str) -> str:
    if not name.strip() or "/" in name:
        raise ValueError(f"invalid node name {name!r}: must be non-blank and contain no '/'")
    return name


def _extension(name: str) -> str | None:
    """Text after the last dot; ``None`` without a dot or for a leading-dot-only name."""
    dot = name.rfind(".")
    return name[dot + 1 :] if dot > 0 else None


class Node(ABC):
    """The component interface shared by files and directories."""

    def __init__(self, name: str) -> None:
        """Validate and store the name; a new node has no parent yet."""
        self._name = _check_name(name)
        self._has_parent = False

    @property
    def name(self) -> str:
        """The node's own name (not a path)."""
        return self._name

    def has_parent(self) -> bool:
        """Return whether the node is already inside a directory."""
        return self._has_parent

    @abstractmethod
    def is_directory(self) -> bool:
        """Return ``True`` for a directory, ``False`` for a file."""

    @abstractmethod
    def size(self) -> int:
        """Total size in bytes."""

    @abstractmethod
    def file_count(self) -> int:
        """Number of files at or below this node (directories are not counted)."""

    @abstractmethod
    def find_by_extension(self, ext: str) -> list[str]:
        """Paths (starting with this node's name) of files whose extension is ``ext``."""

    @abstractmethod
    def listing(self) -> list[str]:
        """Indented tree listing, one line per node, two spaces per level."""

    @abstractmethod
    def add(self, child: Node) -> None:
        """Add ``child`` to this node (only directories accept children)."""

    def contains(self, node: Node) -> bool:
        """Return whether ``node`` is this node or lies anywhere below it (by identity)."""
        return node is self

    # Recursive helpers: the public methods start the recursion with sensible
    # defaults, the helpers carry the path prefix or the depth along.
    @abstractmethod
    def _find(self, ext: str, prefix: str) -> list[str]: ...

    @abstractmethod
    def _lines(self, depth: int) -> list[str]: ...


class File(Node):
    """A leaf: a named file with a size in bytes."""

    def __init__(self, name: str, size_bytes: int) -> None:
        """Create a file.

        Raises:
            ValueError: for a blank name, a name containing ``/`` or a negative size.
        """
        super().__init__(name)
        if size_bytes < 0:
            raise ValueError(f"file size must be >= 0, got {size_bytes}")
        self._size = size_bytes

    def is_directory(self) -> bool:
        """Always ``False``."""
        return False

    def size(self) -> int:
        """The file's own size."""
        return self._size

    def file_count(self) -> int:
        """Always 1."""
        return 1

    def find_by_extension(self, ext: str) -> list[str]:
        """``[name]`` if the extension matches, else ``[]``."""
        return self._find(ext, "")

    def listing(self) -> list[str]:
        """A single line, e.g. ``["README (7 B)"]``."""
        return self._lines(0)

    def add(self, child: Node) -> None:
        """Always fails: a file cannot have children.

        Raises:
            NotADirectoryError: always.
        """
        raise NotADirectoryError(f"{self._name} is a file and cannot have children")

    def _find(self, ext: str, prefix: str) -> list[str]:
        return [prefix + self._name] if _extension(self._name) == ext else []

    def _lines(self, depth: int) -> list[str]:
        return [f"{'  ' * depth}{self._name} ({self._size} B)"]


class Directory(Node):
    """A composite: a named container of files and directories."""

    def __init__(self, name: str) -> None:
        """Create an empty directory (``ValueError`` for an invalid name)."""
        super().__init__(name)
        self._children: list[Node] = []

    def children(self) -> list[Node]:
        """The direct children, sorted by name (a copy: callers cannot bypass ``add``)."""
        return sorted(self._children, key=lambda c: c.name)

    def is_directory(self) -> bool:
        """Always ``True``."""
        return True

    def size(self) -> int:
        """Sum of the children's sizes; 0 when empty."""
        return sum(child.size() for child in self._children)

    def file_count(self) -> int:
        """Number of files anywhere below this directory."""
        return sum(child.file_count() for child in self._children)

    def find_by_extension(self, ext: str) -> list[str]:
        """Matching file paths in listing order, e.g. ``["home/notes/todo.txt"]``."""
        return self._find(ext, "")

    def listing(self) -> list[str]:
        """The tree, e.g. ``["src/ (150 B)", "  main.go (120 B)"]``."""
        return self._lines(0)

    def contains(self, node: Node) -> bool:
        """Return whether ``node`` is this directory or anywhere below it."""
        return node is self or any(child.contains(node) for child in self._children)

    def add(self, child: Node) -> None:
        """Add ``child`` below this directory.

        Raises:
            TreeError: if ``child`` is this directory or one of its ancestors
                (a directory cannot contain itself), if ``child`` already has a
                parent, or if a child with the same name exists. Nothing changes.
        """
        # "child contains self" covers both add(self) and adding an ancestor:
        # either way the tree would become a cycle and size() would hit RecursionError.
        if child.contains(self):
            raise TreeError(f"{child.name} cannot go inside {self._name}: a directory cannot contain itself")
        if child.has_parent():
            raise TreeError(f"{child.name} is already inside another directory")
        if any(existing.name == child.name for existing in self._children):
            raise TreeError(f"{self._name} already has a child named {child.name}")
        self._children.append(child)
        child._has_parent = True

    def _find(self, ext: str, prefix: str) -> list[str]:
        here = f"{prefix}{self._name}/"
        return [path for child in self.children() for path in child._find(ext, here)]

    def _lines(self, depth: int) -> list[str]:
        lines = [f"{'  ' * depth}{self._name}/ ({self.size()} B)"]
        for child in self.children():
            lines.extend(child._lines(depth + 1))
        return lines


def main() -> None:
    """Demo: build a small tree, ask files and directories the same questions, and break the rules.

    Run from ``designpatterns/python``::

        python3 -m structural.composite.filesystem
    """
    print("== Composite (files and directories) ==")
    home = Directory("home")
    notes = Directory("notes")
    home.add(notes)
    readme = File("README", 7)
    home.add(readme)
    notes.add(File("todo.txt", 40))
    notes.add(File("ideas.txt", 25))
    notes.add(Directory("empty"))
    print("home.listing() ->")
    for line in home.listing():
        print(f"  {line}")
    # The same calls work on a leaf and on a whole subtree.
    print(f"size(): home={home.size()} B, notes={notes.size()} B, README={readme.size()} B")
    print(f"file_count(): home={home.file_count()}, README={readme.file_count()}")
    print(f"find_by_extension('txt') -> {home.find_by_extension('txt')}")
    print(f"empty directory size -> {Directory('tmp').size()} B")
    try:
        notes.add(home)
    except TreeError as exc:
        print(f"notes.add(home) -> error: {exc}")
    try:
        home.add(File("README", 1))
    except TreeError as exc:
        print(f"home.add(File('README')) -> error: {exc}")
    try:
        readme.add(File("x", 1))
    except NotADirectoryError as exc:
        print(f"README.add(...) -> error: {exc}")


if __name__ == "__main__":
    main()
