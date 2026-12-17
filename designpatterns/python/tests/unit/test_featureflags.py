"""Unit tests for the Feature Flags pattern (microservices/featureflags).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.featureflags import (
    AttributeRule,
    Evaluation,
    EvaluationContext,
    FeatureFlags,
    FlagDefinition,
    FlagError,
    Reason,
)

pytestmark = pytest.mark.unit


@pytest.fixture
def flags() -> FeatureFlags:
    store = FeatureFlags()
    store.define(FlagDefinition(
        "new-checkout", allowlist=("qa",), denylist=("vip",),
        rules=(AttributeRule("country", "DE", True), AttributeRule("plan", "free", False)),
        rollout_percent=0,
    ))
    return store


def ev(flags: FeatureFlags, user: str = "", default: bool = False, **attributes: str) -> Evaluation:
    return flags.evaluate("new-checkout", EvaluationContext(user, attributes), default)


def test_allowlist_and_denylist(flags: FeatureFlags) -> None:
    assert ev(flags, "qa") == Evaluation(True, Reason.ALLOWLIST)
    assert ev(flags, "vip", country="DE") == Evaluation(False, Reason.DENYLIST)


def test_first_matching_rule_wins(flags: FeatureFlags) -> None:
    assert ev(flags, "u", country="DE", plan="free") == Evaluation(True, Reason.RULE)
    assert ev(flags, "u", plan="free") == Evaluation(False, Reason.RULE)
    assert ev(flags, "u", country="de") == Evaluation(False, Reason.DEFAULT)


def test_kill_switch_overrides_everything(flags: FeatureFlags) -> None:
    flags.kill("new-checkout")
    assert ev(flags, "qa", True) == Evaluation(False, Reason.KILL_SWITCH)
    flags.enable("new-checkout")
    assert ev(flags, "qa").value is True


def test_rollout_of_100_and_0(flags: FeatureFlags) -> None:
    flags.set_rollout("new-checkout", 100)
    assert ev(flags, "someone") == Evaluation(True, Reason.ROLLOUT)
    assert ev(flags, "") == Evaluation(False, Reason.DEFAULT)
    flags.set_rollout("new-checkout", 0)
    assert ev(flags, "someone").reason is Reason.DEFAULT


def test_rollout_is_stable_per_user() -> None:
    store = FeatureFlags()
    store.define(FlagDefinition("f", rollout_percent=50))
    users = [f"u{i}" for i in range(100)]
    first = [store.is_enabled("f", EvaluationContext(u)) for u in users]
    assert first == [store.is_enabled("f", EvaluationContext(u)) for u in users]
    assert 20 < sum(first) < 80


def test_default_value_and_unknown_flag(flags: FeatureFlags) -> None:
    flags.define(FlagDefinition("on-by-default", default_value=True))
    assert flags.evaluate("on-by-default", EvaluationContext("u"), False) == Evaluation(True, Reason.DEFAULT)
    assert flags.evaluate("ghost", EvaluationContext("u"), True) == Evaluation(True, Reason.UNKNOWN_FLAG)
    assert flags.is_enabled("ghost", EvaluationContext("u")) is False


@pytest.mark.parametrize("definition", [FlagDefinition(""), FlagDefinition("x", rollout_percent=-1),
                                        FlagDefinition("x", rollout_percent=101), FlagDefinition("new-checkout")])
def test_invalid_definitions(flags: FeatureFlags, definition: FlagDefinition) -> None:
    with pytest.raises(FlagError):
        flags.define(definition)


def test_operations_on_unknown_flags(flags: FeatureFlags) -> None:
    for action in (lambda: flags.kill("x"), lambda: flags.enable("x"), lambda: flags.set_rollout("x", 5)):
        with pytest.raises(FlagError):
            action()
    with pytest.raises(FlagError):
        flags.set_rollout("new-checkout", 200)
