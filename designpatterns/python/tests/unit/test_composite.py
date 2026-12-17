"""Unit tests for the Composite pattern (structural/composite).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.composite import Directory, File, Node, TreeError

pytestmark = pytest.mark.unit


def sample_tree() -> Directory:
    root, docs = Directory("root"), Directory("docs")
    docs.add(File("a.txt", 40))
    docs.add(File("b.md", 60))
    root.add(docs)
    root.add(File("c.txt", 5))
    root.add(Directory("empty"))
    return root


def test_file_and_directory_share_the_interface() -> None:
    nodes: list[Node] = [File("x.txt", 3), sample_tree()]
    assert [n.size() for n in nodes] == [3, 105]
    assert [n.file_count() for n in nodes] == [1, 3]
    assert [n.is_directory() for n in nodes] == [False, True]


def test_empty_directory_has_size_zero() -> None:
    assert Directory("empty").size() == 0
    assert Directory("empty").listing() == ["empty/ (0 B)"]


def test_listing_is_sorted_ordinally_and_indented() -> None:
    root = Directory("p")
    for name in ["src", "Build", "README", "app.bin"]:
        root.add(File(name, 1))
    assert root.listing() == ["p/ (4 B)", "  Build (1 B)", "  README (1 B)", "  app.bin (1 B)", "  src (1 B)"]
    assert [c.name for c in root.children()] == ["Build", "README", "app.bin", "src"]


def test_find_by_extension_uses_the_last_dot() -> None:
    root = Directory("home")
    for name in ["todo.txt", "notes.txt.bak", ".txt", "Makefile", "TODO.TXT"]:
        root.add(File(name, 1))
    assert root.find_by_extension("txt") == ["home/todo.txt"]
    assert root.find_by_extension("bak") == ["home/notes.txt.bak"]
    assert File("a.txt", 1).find_by_extension("txt") == ["a.txt"]


def test_adding_to_a_file_is_an_error() -> None:
    with pytest.raises(NotADirectoryError):
        File("a.txt", 1).add(File("b.txt", 1))


def test_a_directory_cannot_contain_itself() -> None:
    a, b, c = Directory("a"), Directory("b"), Directory("c")
    with pytest.raises(TreeError):
        a.add(a)
    a.add(b)
    b.add(c)
    for parent in (b, c):
        with pytest.raises(TreeError):
            parent.add(a)
    assert a.listing() == ["a/ (0 B)", "  b/ (0 B)", "    c/ (0 B)"]
    assert a.contains(c) and not c.contains(a)


def test_a_node_has_one_parent_and_names_are_unique() -> None:
    x, y, f = Directory("x"), Directory("y"), File("f.txt", 10)
    x.add(f)
    assert f.has_parent()
    with pytest.raises(TreeError):
        y.add(f)
    with pytest.raises(TreeError):
        x.add(File("f.txt", 99))
    assert (x.size(), y.size()) == (10, 0)


@pytest.mark.parametrize(("name", "size"), [("", 1), ("  ", 1), ("a/b", 1), ("ok.txt", -1)])
def test_invalid_names_and_sizes(name: str, size: int) -> None:
    with pytest.raises(ValueError):
        File(name, size)


def test_children_is_a_copy() -> None:
    root = sample_tree()
    root.children().clear()
    assert root.file_count() == 3
