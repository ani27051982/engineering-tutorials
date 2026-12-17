"""Regression: every request in fixtures/regression/backendforfrontend.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import dataclasses
from typing import Any

import pytest

from microservices.backendforfrontend import CatalogService, MobileBff, Product, WebBff
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("backendforfrontend")
CATALOG = CatalogService([Product(**p) for p in FIXTURE["products"]])
BFFS = {
    "mobile": MobileBff(CATALOG, FIXTURE["mobile_page_size"]),
    "web": WebBff(CATALOG, FIXTURE["web_page_size"], FIXTURE["related_limit"]),
}
REQUESTS = [(c["name"], r) for c in FIXTURE["cases"] for r in c["requests"]]


@pytest.mark.parametrize(("name", "req"), REQUESTS, ids=[f"{n}:{r['client']}:{r['op']}:{r['arg']}" for n, r in REQUESTS])
def test_bff_request(name: str, req: dict[str, Any]) -> None:
    try:
        # asdict recurses into nested dataclasses, giving the JSON shape the client receives.
        actual: Any = dataclasses.asdict(getattr(BFFS[req["client"]], req["op"])(req["arg"]))
    except (LookupError, ValueError):
        actual = "error"
    assert actual == req["expected"], name
