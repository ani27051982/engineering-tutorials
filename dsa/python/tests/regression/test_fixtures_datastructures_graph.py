"""Regression: replay datastructures/graph.json against BOTH graph representations.

The adjacency list and the adjacency matrix share one interface, so every
script must give identical results on both.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.graph import AdjacencyListGraph, AdjacencyMatrixGraph
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/graph.json"


@pytest.mark.parametrize("graph_type", [AdjacencyListGraph, AdjacencyMatrixGraph], ids=["list", "matrix"])
@pytest.mark.parametrize("case", op_script_cases(FIXTURE))
def test_graph_operation_script(case: dict[str, Any], graph_type: type) -> None:
    replay_ds_script(graph_type(*case["args"]), case["ops"], case["expected"], case["name"])


def test_graph_fixture_has_cases() -> None:
    assert load_fixture(FIXTURE)["cases"]
