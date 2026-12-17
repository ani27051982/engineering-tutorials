"""Regression: every bucket and case in fixtures/regression/featureflags.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.canary import fnv1a32, stable_bucket
from microservices.featureflags import (
    AttributeRule,
    EvaluationContext,
    FeatureFlags,
    FlagDefinition,
    FlagError,
    Reason,
)
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("featureflags")


def definition(raw: dict[str, Any]) -> FlagDefinition:
    """Build a FlagDefinition from its fixture JSON."""
    return FlagDefinition(
        name=raw["name"], enabled=raw["enabled"], default_value=raw["default_value"],
        allowlist=tuple(raw["allowlist"]), denylist=tuple(raw["denylist"]),
        rules=tuple(AttributeRule(r["attribute"], r["equals"], r["value"]) for r in raw["rules"]),
        rollout_percent=raw["rollout_percent"],
    )


def test_reasons_match_the_fixture() -> None:
    assert [r.value for r in Reason] == FIXTURE["reasons"]


@pytest.mark.parametrize("item", FIXTURE["buckets"], ids=lambda b: b["key"])
def test_rollout_bucket_of_flag_and_user(item: dict[str, Any]) -> None:
    assert item["key"] == f"{item['flag']}:{item['user']}"
    assert fnv1a32(item["key"]) == item["fnv1a32"]
    assert stable_bucket(item["key"]) == item["bucket"]


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_featureflags_case(case: dict[str, Any]) -> None:
    flags = FeatureFlags()
    for raw in case["flags"]:
        flags.define(definition(raw))
    actual: list[Any] = []
    for op, *args in case["ops"]:
        try:
            if op == "evaluate":
                name, user, attributes, default = args
                result = flags.evaluate(name, EvaluationContext(user, attributes), default)
                actual.append({"value": result.value, "reason": result.reason.value})
            elif op in ("kill", "enable"):
                getattr(flags, op)(args[0])
                actual.append(None)
            elif op == "set_rollout":
                flags.set_rollout(args[0], args[1])
                actual.append(None)
            elif op == "define":
                flags.define(definition(args[0]))
                actual.append(None)
            else:
                raise AssertionError(op)
        except FlagError:
            actual.append("error")
    assert actual == case["expected"]
