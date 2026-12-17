"""Unit tests for the API Composition pattern (microservices/apicomposition).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apicomposition import (
    ApiComposer,
    CompositionError,
    Order,
    OrderDetailsComposer,
    OrderLine,
    User,
)

pytestmark = pytest.mark.unit


class Users:
    def __init__(self, fail: bool = False) -> None:
        self.fail = fail
        self.calls = 0

    def get_user(self, user_id: str) -> User:
        self.calls += 1
        if self.fail:
            raise TimeoutError("users timed out")
        return User(user_id, "Ada")


class Orders:
    def __init__(self, fail: bool = False) -> None:
        self.fail = fail
        self.calls = 0

    def get_order(self, order_id: str) -> Order:
        self.calls += 1
        if self.fail or order_id != "o-1":
            raise LookupError(f"order {order_id} not found")
        return Order("o-1", "u-1", [OrderLine("book", 2, 1500), OrderLine("pen", 1, 250)])


class Recommendations:
    def __init__(self, fail: bool = False, skus: list[str] | None = None) -> None:
        self.fail = fail
        self.skus = ["lamp"] if skus is None else skus
        self.calls = 0

    def recommend(self, user_id: str) -> list[str]:
        self.calls += 1
        if self.fail:
            raise ConnectionError("recommendations down")
        return self.skus


def test_composes_all_three_parts() -> None:
    details = OrderDetailsComposer(Users(), Orders(), Recommendations()).get_order_details("u-1", "o-1")
    assert (details.order_id, details.user_name, details.total_cents, details.item_count) == ("o-1", "Ada", 3250, 3)
    assert details.recommendations == ["lamp"]
    assert details.errors == []
    assert [line.sku for line in details.items] == ["book", "pen"]


def test_optional_failure_gives_a_partial_response() -> None:
    details = OrderDetailsComposer(Users(), Orders(), Recommendations(fail=True)).get_order_details("u-1", "o-1")
    assert details.recommendations is None
    assert details.errors == ["recommendations"]
    assert details.total_cents == 3250


def test_required_failure_fails_the_request_but_every_part_is_still_called() -> None:
    users, orders, recs = Users(fail=True), Orders(fail=True), Recommendations()
    with pytest.raises(CompositionError) as info:
        OrderDetailsComposer(users, orders, recs).get_order_details("u-1", "o-1")
    assert info.value.part == "user"  # first failed required part in part order
    assert isinstance(info.value.cause, TimeoutError)
    assert (users.calls, orders.calls, recs.calls) == (1, 1, 1)


def test_unknown_order_is_a_required_failure() -> None:
    with pytest.raises(CompositionError, match="order"):
        OrderDetailsComposer(Users(), Orders(), Recommendations()).get_order_details("u-1", "o-404")


def test_empty_recommendations_are_a_success() -> None:
    details = OrderDetailsComposer(Users(), Orders(), Recommendations(skus=[])).get_order_details("u-1", "o-1")
    assert details.recommendations == []
    assert details.errors == []


def test_generic_composer_keeps_part_order_and_failure_messages() -> None:
    composition = (
        ApiComposer()
        .add_part("a", True, lambda: 1)
        .add_part("b", False, lambda: (_ for _ in ()).throw(RuntimeError("b broke")))
        .add_part("c", False, lambda: 3)
        .compose()
    )
    assert composition.values == {"a": 1, "c": 3}
    assert [(f.part, f.message) for f in composition.errors] == [("b", "b broke")]


def test_duplicate_part_names_are_rejected() -> None:
    composer = ApiComposer().add_part("a", True, lambda: 1)
    with pytest.raises(ValueError):
        composer.add_part("a", False, lambda: 2)


def test_composer_with_no_parts_is_empty() -> None:
    composition = ApiComposer().compose()
    assert composition.values == {} and composition.errors == []
