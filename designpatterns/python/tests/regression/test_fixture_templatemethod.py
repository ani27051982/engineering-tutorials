"""Regression: every case in fixtures/regression/templatemethod.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.templatemethod import ExportError, create_exporter
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

DATA = load_fixture("templatemethod")


@pytest.mark.parametrize("case", DATA["cases"], ids=lambda c: c["name"])
def test_templatemethod_case(case: dict[str, Any]) -> None:
    try:
        result = create_exporter(case["format"], case["columns"]).export(case["rows"])
        actual: Any = {"lines": list(result.lines), "steps": list(result.steps)}
    except ExportError:
        actual = "error"
    assert actual == case["expected"]
