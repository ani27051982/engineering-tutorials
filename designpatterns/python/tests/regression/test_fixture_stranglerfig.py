"""Regression: every case in fixtures/regression/stranglerfig.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.apigateway import Request, Response
from microservices.stranglerfig import StranglerError, StranglerRouter
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("stranglerfig")["cases"]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_stranglerfig_case(case: dict[str, Any]) -> None:
    modern_calls = 0

    def legacy(request: Request) -> Response:
        return Response(200, f"ok:{request.path}")

    def modern(request: Request) -> Response:
        nonlocal modern_calls
        modern_calls += 1
        if request.path in case["modern_fails"]:
            return Response(500, "boom")
        if request.path in case["modern_differs"]:
            return Response(200, f"ok:{request.path}:v2")
        return Response(200, f"ok:{request.path}")

    router = StranglerRouter(legacy, modern)
    actual: list[Any] = []
    for op, *args in case["ops"]:
        try:
            if op in ("shadow", "migrate", "rollback"):
                getattr(router, op)(args[0])
                actual.append(None)
            elif op == "route":
                actual.append(router.route(args[0]))
            elif op == "handle":
                response = router.handle(Request(args[0], args[1]))
                actual.append(f"{response.status}:{response.body}")
            elif op == "mismatches":
                actual.append(router.mismatches())
            elif op == "routes":
                actual.append(router.routes())
            elif op == "modern_calls":
                actual.append(modern_calls)
            else:
                raise AssertionError(op)
        except StranglerError:
            actual.append("error")
    assert actual == case["expected"]
