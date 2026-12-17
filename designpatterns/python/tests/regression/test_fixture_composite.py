"""Regression: every case in fixtures/regression/composite.json, plus named bugs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from structural.composite import Directory, File, Node
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("composite")["cases"]


def run(ops: list[list[Any]]) -> list[Any]:
    """Replay a script; the table maps names to the most recently created node."""
    nodes: dict[str, Node] = {}
    out: list[Any] = []
    for kind, *args in ops:
        try:
            if kind == "dir":
                nodes[args[0]] = Directory(args[0])
                result: Any = None
            elif kind == "file":
                nodes[args[0]] = File(args[0], args[1])
                result = None
            elif kind == "add":
                nodes[args[0]].add(nodes[args[1]])
                result = None
            elif kind == "size":
                result = nodes[args[0]].size()
            elif kind == "file_count":
                result = nodes[args[0]].file_count()
            elif kind == "find":
                result = nodes[args[0]].find_by_extension(args[1])
            elif kind == "listing":
                result = nodes[args[0]].listing()
            else:
                raise AssertionError(f"unknown op {kind!r}")
        except (ValueError, NotADirectoryError):  # TreeError is a ValueError
            result = "error"
        out.append(result)
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_composite_case(case: dict[str, Any]) -> None:
    assert run(case["ops"]) == case["expected"]


def test_find_must_not_match_an_extension_in_the_middle_of_a_name() -> None:
    """Bug: ``".txt" in name`` (or ``name.split(".")[1]``) matched ``notes.txt.bak``."""
    root = Directory("r")
    root.add(File("notes.txt.bak", 1))
    root.add(File("archive.tar.gz", 1))
    assert root.find_by_extension("txt") == []
    assert root.find_by_extension("tar") == []


def test_adding_an_ancestor_must_fail_instead_of_making_size_recurse_forever() -> None:
    """Bug: checking only ``child is self`` let ``c.add(a)`` close a cycle a -> b -> c -> a."""
    a, b, c = Directory("a"), Directory("b"), Directory("c")
    a.add(b)
    b.add(c)
    with pytest.raises(ValueError):
        c.add(a)
    assert a.size() == 0


def test_listing_order_must_be_ordinal_not_insertion_or_case_folded() -> None:
    """Bug: listing children in insertion order (or ``key=str.lower``) made output differ between runs and languages."""
    root = Directory("r")
    for name in ["b", "B", "a", "A"]:
        root.add(File(name, 0))
    assert [line.strip() for line in root.listing()[1:]] == ["A (0 B)", "B (0 B)", "a (0 B)", "b (0 B)"]
