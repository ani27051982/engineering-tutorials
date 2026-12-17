"""Regression: every case in fixtures/regression/sidecar.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.apigateway import REQUEST_ID_HEADER, Request, Response
from microservices.sidecar import AUTHORIZATION_HEADER, Sidecar, SidecarConfig
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("sidecar")["cases"]


class ScriptedApp:
    """Answers each call with the next scripted status and remembers what it saw."""

    def __init__(self) -> None:
        self.statuses: list[int] = []
        self.calls: list[tuple[str, str]] = []  # (Authorization, request id)

    def __call__(self, request: Request) -> Response:
        index = len(self.calls)
        self.calls.append((request.headers.get(AUTHORIZATION_HEADER, ""), request.headers[REQUEST_ID_HEADER]))
        status = 200 if not self.statuses else self.statuses[min(index, len(self.statuses) - 1)]
        return Response(status, f"{request.method} {request.path}")


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_sidecar_case(case: dict[str, Any]) -> None:
    app = ScriptedApp()
    cfg = case["config"]
    sidecar = Sidecar(app, SidecarConfig(cfg["auth_token"], cfg["retry_idempotent"]))
    results: list[dict[str, Any] | None] = []
    for step in case["steps"]:
        if step["op"] == "reconfigure":
            sidecar.reconfigure(SidecarConfig(step["auth_token"], step["retry_idempotent"]))
            results.append(None)
            continue
        app.statuses, app.calls = step["app_statuses"], []
        headers = {REQUEST_ID_HEADER: step["request_id"]} if step["request_id"] else {}
        response = sidecar.handle(Request(step["method"], step["path"], headers))
        auth_seen, id_seen = app.calls[-1]
        assert response.headers[REQUEST_ID_HEADER] == id_seen
        results.append({"status": response.status, "attempts": len(app.calls), "request_id": id_seen,
                        "auth_seen": auth_seen})
    metrics = [{"route": m.route, "count": m.count, "errors": m.errors} for m in sidecar.metrics()]
    assert {"results": results, "log": sidecar.log(), "metrics": metrics} == case["expected"]
