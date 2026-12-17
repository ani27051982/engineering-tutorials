"""Regression: every request in fixtures/regression/apigateway.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.apigateway import Router
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("apigateway")["cases"]
REQUESTS = [(case, request) for case in CASES for request in case["requests"]]


@pytest.mark.parametrize(
    ("case", "request_"), REQUESTS, ids=[f"{c['name']}:{r['path']}" for c, r in REQUESTS]
)
def test_route_case(case: dict[str, Any], request_: dict[str, str]) -> None:
    router = Router([(prefix, service) for prefix, service in case["routes"]])
    # The fixture spells "no route" as the string "404"; the router returns None.
    assert (router.resolve(request_["path"]) or "404") == request_["expected"]
