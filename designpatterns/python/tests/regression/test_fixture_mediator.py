"""Regression: every case in fixtures/regression/mediator.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.mediator import ChatRoom, MembershipError, User
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("mediator")["cases"]


def run_case(ops: list[list[Any]]) -> dict[str, Any]:
    """One User per distinct name, created when the name first appears."""
    room = ChatRoom()
    users: dict[str, User] = {}

    def user(name: str) -> User:
        if name not in users:
            users[name] = User(name, room)
        return users[name]

    results: list[Any] = []
    for op in ops:
        for name in op[1:3] if op[0] == "send_to" else op[1:2]:
            user(name)
        try:
            if op[0] == "join":
                results.append(room.join(user(op[1])))
            elif op[0] == "leave":
                results.append(room.leave(user(op[1])))
            elif op[0] == "send":
                results.append(user(op[1]).send(op[2]))
            elif op[0] == "send_to":
                results.append(user(op[1]).send_to(op[2], op[3]))
            else:
                raise AssertionError(f"unknown op {op[0]!r}")
        except (MembershipError, ValueError):
            results.append("error")
    return {"results": results, "logs": {name: u.received() for name, u in users.items()}}


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_mediator_case(case: dict[str, Any]) -> None:
    assert run_case(case["ops"]) == case["expected"]
