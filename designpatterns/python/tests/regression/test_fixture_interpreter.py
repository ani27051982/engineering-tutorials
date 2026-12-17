"""Regression: every case in fixtures/regression/interpreter.json.

``expected[i]`` is ``"error"`` when the input does not parse, otherwise
``{"canonical": ..., "value": int or "error"}``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.interpreter import ExpressionError, ExpressionSyntaxError, parse
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

DATA = load_fixture("interpreter")


def run(source: str, variables: dict[str, int]) -> Any:
    try:
        tree = parse(source)
    except ExpressionSyntaxError:
        return "error"
    try:
        value: Any = tree.evaluate(variables)
    except ExpressionError:
        value = "error"
    return {"canonical": tree.to_string(), "value": value}


@pytest.mark.parametrize("case", DATA["cases"], ids=lambda c: c["name"])
def test_interpreter_case(case: dict[str, Any]) -> None:
    assert [run(source, case["variables"]) for source in case["inputs"]] == case["expected"]
