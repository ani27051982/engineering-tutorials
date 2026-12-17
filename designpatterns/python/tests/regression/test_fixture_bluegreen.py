"""Regression: every case in fixtures/regression/bluegreen.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.apigateway import Handler, Request, Response
from microservices.bluegreen import BlueGreenDeployment, DeploymentError
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("bluegreen")["cases"]


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_bluegreen_case(case: dict[str, Any]) -> None:
    def handler_for(version: str) -> Handler:
        def handler(request: Request) -> Response:
            if request.path == "/health":
                return Response(503, "unhealthy") if version in case["unhealthy"] else Response(200, "ok")
            return Response(200, version)

        return handler

    bg = BlueGreenDeployment(case["initial_version"], handler_for(case["initial_version"]))
    actual: list[Any] = []
    for op, *args in case["ops"]:
        try:
            if op == "deploy":
                actual.append(bg.deploy(args[0], handler_for(args[0])))
            elif op in ("begin_switch", "complete_switch", "switch_over", "rollback"):
                actual.append(getattr(bg, op)())
            elif op == "abort_switch":
                bg.abort_switch()
                actual.append(None)
            elif op == "live":
                actual.append(bg.live())
            elif op == "version":
                actual.append(bg.version_of(args[0]))
            elif op == "is_switching":
                actual.append(bg.is_switching())
            elif op == "serve":
                actual.append(bg.handle(Request("GET", args[0])).body)
            else:
                raise AssertionError(op)
        except DeploymentError:
            actual.append("error")
    assert actual == case["expected"]
