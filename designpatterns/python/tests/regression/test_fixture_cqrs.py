"""Regression: every case in fixtures/regression/cqrs.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import asdict
from typing import Any

import pytest

from microservices.cqrs import CatalogProjector, CatalogWriteModel, ProductListView
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("cqrs")["cases"]


def run(ops: list[list[Any]]) -> list[Any]:
    write = CatalogWriteModel()
    view = ProductListView()
    projector = CatalogProjector(write, view)
    calls = {
        "create_product": write.create_product,
        "change_price": write.change_price,
        "adjust_stock": write.adjust_stock,
        "project": projector.project,
        "lag": projector.lag,
        "list_category": lambda c: [asdict(r) for r in view.list_category(c)],
        "categories": view.categories,
    }
    out: list[Any] = []
    for op, *args in ops:
        try:
            out.append(calls[op](*args))
        except Exception:  # noqa: BLE001
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_cqrs_case(case: dict[str, Any]) -> None:
    assert run(case["ops"]) == case["expected"]
