"""Regression: every hash and case in fixtures/regression/canary.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.apigateway import Request, Response
from microservices.canary import CANARY_STAGES, CanaryError, CanaryRelease, fnv1a32, stable_bucket
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("canary")


def test_stages_match_the_fixture() -> None:
    assert list(CANARY_STAGES) == FIXTURE["stages"]


@pytest.mark.parametrize("item", FIXTURE["hashes"], ids=lambda h: repr(h["key"]))
def test_known_hash_values(item: dict[str, Any]) -> None:
    assert fnv1a32(item["key"]) == item["fnv1a32"]
    assert stable_bucket(item["key"]) == item["bucket"]


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_canary_case(case: dict[str, Any]) -> None:
    cfg = case["config"]
    release = CanaryRelease(lambda _r: Response(200, "stable"), lambda _r: Response(case["canary_status"], "canary"),
                            cfg["threshold_per_mille"], cfg["min_requests"])
    actual: list[Any] = []
    for op, *args in case["ops"]:
        try:
            if op == "promote":
                actual.append(release.promote())
            elif op == "rollback":
                release.rollback()
                actual.append(None)
            elif op == "percent":
                actual.append(release.percent())
            elif op == "state":
                actual.append(release.state().value)
            elif op == "route":
                actual.append(release.route(args[0]))
            elif op == "bucket":
                actual.append(stable_bucket(args[0]))
            elif op == "record":
                release.record(args[0], args[1])
                actual.append(None)
            elif op == "serve":
                response = release.serve(args[0], Request("GET", "/"))
                actual.append(f"{response.body}:{response.status}")
            elif op == "metrics":
                m = release.metrics(args[0])
                actual.append([m.requests, m.errors])
            elif op == "stage_metrics":
                m = release.stage_metrics()
                actual.append([m.requests, m.errors])
            else:
                raise AssertionError(op)
        except CanaryError:
            actual.append("error")
    assert actual == case["expected"]
