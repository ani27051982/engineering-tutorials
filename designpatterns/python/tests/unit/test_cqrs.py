"""Unit tests for CQRS (microservices/cqrs).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.cqrs import (
    CatalogProjector,
    CatalogWriteModel,
    CommandRejectedError,
    PriceChanged,
    ProductCreated,
    ProductListView,
    ProductRow,
    StockAdjusted,
)

pytestmark = pytest.mark.unit


def catalogue() -> tuple[CatalogWriteModel, ProductListView, CatalogProjector]:
    write, view = CatalogWriteModel(), ProductListView()
    return write, view, CatalogProjector(write, view)


def test_commands_record_events_with_positions() -> None:
    write, _, _ = catalogue()
    write.create_product("p1", "Mug", "kitchen", 1200)
    write.change_price("p1", 999)
    write.adjust_stock("p1", 4)
    write.adjust_stock("p1", -1)
    assert write.events_after(0) == [
        ProductCreated(1, "p1", "Mug", "kitchen", 1200),
        PriceChanged(2, "p1", 999),
        StockAdjusted(3, "p1", 4, 4),
        StockAdjusted(4, "p1", -1, 3),
    ]
    assert write.events_after(3) == [StockAdjusted(4, "p1", -1, 3)]
    assert write.last_position() == 4


def test_read_side_is_stale_until_projected() -> None:
    write, view, projector = catalogue()
    write.create_product("p1", "Mug", "kitchen", 1200)
    assert view.list_category("kitchen") == []
    assert projector.lag() == 1
    assert projector.project() == 1
    assert view.list_category("kitchen") == [ProductRow("p1", "Mug", 1200, False)]
    write.adjust_stock("p1", 2)
    assert view.list_category("kitchen")[0].in_stock is False  # stale
    projector.project()
    assert view.list_category("kitchen")[0].in_stock is True


def test_rows_are_sorted_by_sku_within_a_category() -> None:
    write, view, projector = catalogue()
    write.create_product("b", "Pan", "kitchen", 1)
    write.create_product("a", "Bowl", "kitchen", 2)
    write.create_product("c", "Lamp", "living", 3)
    projector.project()
    assert [r.sku for r in view.list_category("kitchen")] == ["a", "b"]
    assert view.categories() == ["kitchen", "living"]
    assert view.list_category("garden") == []


@pytest.mark.parametrize(
    "args",
    [("", "Mug", "k", 1), ("p", "", "k", 1), ("p", "Mug", "", 1), ("p", "Mug", "k", 0), ("p", "Mug", "k", -5)],
)
def test_create_product_validation(args: tuple[str, str, str, int]) -> None:
    write, _, _ = catalogue()
    with pytest.raises(CommandRejectedError):
        write.create_product(*args)
    assert write.last_position() == 0


def test_duplicate_sku_and_unknown_sku_are_rejected() -> None:
    write, _, _ = catalogue()
    write.create_product("p1", "Mug", "kitchen", 1200)
    with pytest.raises(CommandRejectedError):
        write.create_product("p1", "Cup", "kitchen", 100)
    with pytest.raises(CommandRejectedError):
        write.change_price("nope", 100)
    with pytest.raises(CommandRejectedError):
        write.adjust_stock("nope", 1)


def test_stock_rules() -> None:
    write, _, _ = catalogue()
    write.create_product("p1", "Mug", "kitchen", 1200)
    with pytest.raises(CommandRejectedError):
        write.adjust_stock("p1", 0)
    with pytest.raises(CommandRejectedError):
        write.adjust_stock("p1", -1)
    write.adjust_stock("p1", 2)
    write.adjust_stock("p1", -2)  # down to exactly zero is fine
    with pytest.raises(CommandRejectedError):
        write.change_price("p1", 0)


def test_same_price_is_accepted_and_recorded() -> None:
    write, _, _ = catalogue()
    write.create_product("p1", "Mug", "kitchen", 1200)
    write.change_price("p1", 1200)
    assert write.last_position() == 2


def test_view_can_be_rebuilt_from_scratch() -> None:
    write, view, projector = catalogue()
    write.create_product("p1", "Mug", "kitchen", 1200)
    write.change_price("p1", 900)
    projector.project()
    # A brand-new read model replays the whole log and ends in the same state.
    fresh = ProductListView()
    assert CatalogProjector(write, fresh).project() == 2
    assert fresh.list_category("kitchen") == view.list_category("kitchen")
