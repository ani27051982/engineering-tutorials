"""Feature flags: decide per user, at run time, whether a feature is on.

Shipping code and releasing a feature become two separate steps: the code is
deployed dark behind a flag, and the flag is opened to testers, a country, or
a percentage of users without another deploy. Evaluation follows one fixed
order, and the first rule that applies decides:

1. unknown flag          -> the caller's default   (reason ``unknown_flag``)
2. kill switch (off)     -> False                  (``kill_switch``)
3. user on the allowlist -> True                   (``allowlist``)
4. user on the denylist  -> False                  (``denylist``)
5. first attribute rule that matches -> its value  (``rule``)
6. percentage rollout    -> True                   (``rollout``)
7. the flag's default value                        (``default``)

Returning the *reason* with the value makes "why is this on for me?" a log
line instead of a debugging session. The rollout buckets ``"<flag>:<user>"``
with the same FNV-1a hash as the canary lesson, so two flags at 30 % pick
different users while each user stays put.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field, replace
from enum import StrEnum

from microservices.canary.stable_hash import stable_bucket


class Reason(StrEnum):
    """Why an evaluation returned its value (values match the fixtures)."""

    KILL_SWITCH = "kill_switch"
    ALLOWLIST = "allowlist"
    DENYLIST = "denylist"
    RULE = "rule"
    ROLLOUT = "rollout"
    DEFAULT = "default"
    UNKNOWN_FLAG = "unknown_flag"


class FlagError(ValueError):
    """An invalid definition or an operation on a flag that does not exist."""


@dataclass(frozen=True)
class AttributeRule:
    """Serve ``value`` when the context attribute ``attribute`` equals ``equals`` exactly."""

    attribute: str
    equals: str
    value: bool


@dataclass(frozen=True)
class FlagDefinition:
    """Everything that decides a flag; ``enabled=False`` is the kill switch."""

    name: str
    enabled: bool = True
    default_value: bool = False
    allowlist: tuple[str, ...] = ()
    denylist: tuple[str, ...] = ()
    rules: tuple[AttributeRule, ...] = ()
    rollout_percent: int = 0


@dataclass(frozen=True)
class EvaluationContext:
    """Who is asking: a user id (``""`` = anonymous) and attributes such as country."""

    user_id: str = ""
    attributes: dict[str, str] = field(default_factory=dict)


@dataclass(frozen=True)
class Evaluation:
    """The decided value and the rule that decided it."""

    value: bool
    reason: Reason


def _check_percent(percent: int) -> None:
    if not 0 <= percent <= 100:
        raise FlagError(f"rollout percent must be in 0..100, got {percent}")


class FeatureFlags:
    """An in-memory flag store."""

    def __init__(self) -> None:
        """Start with no flags."""
        self._flags: dict[str, FlagDefinition] = {}

    def define(self, definition: FlagDefinition) -> None:
        """Add a flag. Raises FlagError for an empty or duplicate name or a bad percentage."""
        if not definition.name:
            raise FlagError("flag name must not be empty")
        if definition.name in self._flags:
            raise FlagError(f"flag {definition.name!r} already exists")
        _check_percent(definition.rollout_percent)
        self._flags[definition.name] = definition

    def _get(self, name: str) -> FlagDefinition:
        try:
            return self._flags[name]
        except KeyError:
            raise FlagError(f"unknown flag {name!r}") from None

    def kill(self, name: str) -> None:
        """Turn the flag off for everybody, whatever the other rules say."""
        self._flags[name] = replace(self._get(name), enabled=False)

    def enable(self, name: str) -> None:
        """Undo :meth:`kill`."""
        self._flags[name] = replace(self._get(name), enabled=True)

    def set_rollout(self, name: str, percent: int) -> None:
        """Change the rollout percentage (0..100)."""
        flag = self._get(name)
        _check_percent(percent)
        self._flags[name] = replace(flag, rollout_percent=percent)

    def evaluate(self, name: str, context: EvaluationContext, default: bool) -> Evaluation:
        """Decide ``name`` for ``context``; never raises (unknown flags give ``default``)."""
        flag = self._flags.get(name)
        if flag is None:
            # Code may ship before its flag is created (or after it is deleted):
            # the caller's default keeps it working.
            return Evaluation(default, Reason.UNKNOWN_FLAG)
        if not flag.enabled:
            return Evaluation(False, Reason.KILL_SWITCH)
        user = context.user_id
        # An anonymous user has no identity to list or to bucket.
        if user and user in flag.allowlist:
            return Evaluation(True, Reason.ALLOWLIST)
        if user and user in flag.denylist:
            return Evaluation(False, Reason.DENYLIST)
        for rule in flag.rules:
            if context.attributes.get(rule.attribute) == rule.equals:
                return Evaluation(rule.value, Reason.RULE)
        if user and stable_bucket(f"{flag.name}:{user}") < flag.rollout_percent:
            return Evaluation(True, Reason.ROLLOUT)
        return Evaluation(flag.default_value, Reason.DEFAULT)

    def is_enabled(self, name: str, context: EvaluationContext, default: bool = False) -> bool:
        """Just the value of :meth:`evaluate`."""
        return self.evaluate(name, context, default).value


def main() -> None:
    """Demo: evaluate one flag for different users and see which rule decided, then the kill switch.

    Run from ``designpatterns/python``::

        python3 -m microservices.featureflags.feature_flags
    """
    print("== Feature flags ==")
    flags = FeatureFlags()
    flags.define(FlagDefinition(
        name="new-checkout",
        allowlist=("qa-1",),
        denylist=("vip-9",),
        rules=(AttributeRule("country", "NL", True),),
        rollout_percent=30,
    ))

    def show(label: str, context: EvaluationContext) -> None:
        result = flags.evaluate("new-checkout", context, default=False)
        print(f"{label} -> {result.value} ({result.reason})")

    # The checks run in a fixed order: kill switch, allowlist, denylist, rules, rollout, default.
    show("qa-1 (allowlisted)", EvaluationContext("qa-1"))
    show("vip-9 in NL (denylist beats the NL rule)", EvaluationContext("vip-9", {"country": "NL"}))
    show("u-5 in NL (rule)", EvaluationContext("u-5", {"country": "NL"}))
    show("anonymous user (edge case: nothing to bucket)", EvaluationContext())
    users = [f"u-{i}" for i in range(1, 101)]
    on_before = {u for u in users if flags.is_enabled("new-checkout", EvaluationContext(u))}
    print(f"rollout 30 % over 100 users -> {len(on_before)} enabled")
    flags.set_rollout("new-checkout", 60)
    on_after = {u for u in users if flags.is_enabled("new-checkout", EvaluationContext(u))}
    # Buckets are stable per user, so widening the rollout only adds users.
    print(f"set_rollout 60 % -> {len(on_after)} enabled; everyone from 30 % kept it: {on_before <= on_after}")
    flags.kill("new-checkout")
    show("kill switch, qa-1", EvaluationContext("qa-1"))
    flags.enable("new-checkout")
    show("enable again, qa-1", EvaluationContext("qa-1"))
    unknown = flags.evaluate("dark-mode", EvaluationContext("u-1"), default=True)
    print(f"unknown flag with default True -> {unknown.value} ({unknown.reason})")
    try:
        flags.set_rollout("new-checkout", 150)
    except FlagError as exc:
        print(f"set_rollout(150) -> error: {exc}")
    try:
        flags.kill("dark-mode")
    except FlagError as exc:
        print(f"kill('dark-mode') -> error: {exc}")


if __name__ == "__main__":
    main()
