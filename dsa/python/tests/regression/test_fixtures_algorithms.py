"""Regression: the shared algorithm fixtures in ../fixtures/regression."""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any

import pytest

from algorithms.dynamicprogramming import (
    coin_change,
    fibonacci,
    fibonacci_memo,
    knapsack,
    lcs,
)
from algorithms.graph import Graph
from algorithms.searching import binary_search, lower_bound
from algorithms.sorting import (
    counting_sort,
    heap_sort,
    insertion_sort,
    merge_sort,
    quick_sort,
)
from algorithms.twopointers import is_palindrome, max_area, pair_sum, remove_duplicates
from tests.support import assert_same, load_fixture

pytestmark = pytest.mark.regression

SORTS: list[Callable[[Sequence[int]], list[int]]] = [insertion_sort, merge_sort, quick_sort, heap_sort, counting_sort]

SORTING = load_fixture("sorting")["cases"]
SEARCHING = load_fixture("searching")["cases"]
GRAPH = load_fixture("graph")
DP = load_fixture("dynamicprogramming")
TWO = load_fixture("twopointers")


def build_graph(case: dict[str, Any], directed: bool) -> Graph:
    g = Graph(case["n"], directed)
    for edge in case["edges"]:
        g.add_edge(*edge)  # [u, v] or [u, v, w]
    return g


# ------------------------------------------------------------------ sorting
@pytest.mark.parametrize("sort", SORTS, ids=lambda f: f.__name__)
@pytest.mark.parametrize("case", SORTING, ids=lambda c: c["name"])
def test_sorting(sort: Callable[[Sequence[int]], list[int]], case: dict[str, Any]) -> None:
    original = list(case["input"])
    assert_same(sort(case["input"]), case["expected"], case["name"])
    assert case["input"] == original, "sort must not mutate its input"


# ---------------------------------------------------------------- searching
@pytest.mark.parametrize("case", SEARCHING, ids=lambda c: c["name"])
def test_searching(case: dict[str, Any]) -> None:
    assert_same(binary_search(case["array"], case["target"]), case["binary_search"], case["name"])
    assert_same(lower_bound(case["array"], case["target"]), case["lower_bound"], case["name"])


# -------------------------------------------------------------------- graph
@pytest.mark.parametrize("case", GRAPH["traversal"], ids=lambda c: c["name"])
def test_graph_traversal(case: dict[str, Any]) -> None:
    g = build_graph(case, case["directed"])
    assert_same(g.bfs(case["source"]), case["bfs"], "bfs")
    assert_same(g.dfs(case["source"]), case["dfs"], "dfs")


@pytest.mark.parametrize("case", GRAPH["shortest_path"], ids=lambda c: c["name"])
def test_graph_dijkstra(case: dict[str, Any]) -> None:
    g = build_graph(case, case["directed"])
    assert_same(g.dijkstra(case["source"]), case["distances"], case["name"])


@pytest.mark.parametrize("case", GRAPH["topological"], ids=lambda c: c["name"])
def test_graph_topological_sort(case: dict[str, Any]) -> None:
    g = build_graph(case, directed=True)  # topological fixtures are always directed
    assert_same(g.topological_sort(), case["order"], case["name"])


# ------------------------------------------------------ dynamic programming
@pytest.mark.parametrize("case", DP["fibonacci"], ids=lambda c: f"n={c['n']}")
def test_fibonacci(case: dict[str, Any]) -> None:
    assert_same(fibonacci(case["n"]), case["expected"], "bottom-up")
    assert_same(fibonacci_memo(case["n"]), case["expected"], "memoised")


@pytest.mark.parametrize("case", DP["coin_change"], ids=lambda c: f"{c['coins']}->{c['amount']}")
def test_coin_change(case: dict[str, Any]) -> None:
    assert_same(coin_change(case["coins"], case["amount"]), case["expected"], "coin_change")


@pytest.mark.parametrize("case", DP["lcs"], ids=lambda c: f"{c['a']!r},{c['b']!r}")
def test_lcs(case: dict[str, Any]) -> None:
    assert_same(lcs(case["a"], case["b"]), case["expected"], "lcs")


@pytest.mark.parametrize("case", DP["knapsack"], ids=lambda c: f"cap={c['capacity']},n={len(c['weights'])}")
def test_knapsack(case: dict[str, Any]) -> None:
    assert_same(knapsack(case["weights"], case["values"], case["capacity"]), case["expected"], "knapsack")


# -------------------------------------------------------------- two pointers
@pytest.mark.parametrize("case", TWO["pair_sum"], ids=lambda c: f"{c['array']}->{c['target']}")
def test_pair_sum(case: dict[str, Any]) -> None:
    assert_same(pair_sum(case["array"], case["target"]), case["expected"], "pair_sum")


@pytest.mark.parametrize("case", TWO["remove_duplicates"], ids=lambda c: repr(c["array"]))
def test_remove_duplicates(case: dict[str, Any]) -> None:
    assert_same(remove_duplicates(case["array"]), case["expected"], "remove_duplicates")


@pytest.mark.parametrize("case", TWO["is_palindrome"], ids=lambda c: repr(c["text"]))
def test_is_palindrome(case: dict[str, Any]) -> None:
    assert_same(is_palindrome(case["text"]), case["expected"], "is_palindrome")


@pytest.mark.parametrize("case", TWO["max_area"], ids=lambda c: repr(c["heights"]))
def test_max_area(case: dict[str, Any]) -> None:
    assert_same(max_area(case["heights"]), case["expected"], "max_area")
