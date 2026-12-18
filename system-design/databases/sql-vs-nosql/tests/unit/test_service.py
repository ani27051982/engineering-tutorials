"""Unit tests for the service behind the HTTP API: per-model calls, comparison, metrics.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.clock import FakeClock
from sqlnosql.cost import OutOfStock
from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.metrics import parse_prometheus_text
from sqlnosql.models import MODELS
from sqlnosql.service import ShopClock, ShopService

pytestmark = pytest.mark.unit


@pytest.fixture(scope="module")
def service():
    return ShopService(FakeClock(DAYS * DAY_MS))


def test_shop_clock_starts_on_the_day_after_the_dataset():
    base = FakeClock(123_456)
    clock = ShopClock(base)
    assert clock.now_ms() == DAYS * DAY_MS
    base.advance(5)
    assert clock.now_ms() == DAYS * DAY_MS + 5


def test_compare_runs_every_model_and_checks_the_answers(service):
    out = service.compare("top_sellers", "books", 5)
    assert out["same_answer"] and out["answers"] is None
    assert set(out["costs"]) == set(MODELS)
    assert out["costs"]["sql"]["scatter"] and not out["costs"]["wide"]["scatter"]


def test_call_records_cost_metrics(service):
    before = service.m_reads.value(model="graph")
    _, cost = service.call("graph", "order_history", "u0001", 5)
    assert service.m_reads.value(model="graph") == before + cost.reads
    assert service.m_ops.value(model="graph", op="order_history", outcome="ok") >= 1


def test_store_errors_are_counted_and_re_raised():
    s = ShopService(FakeClock(DAYS * DAY_MS))
    with pytest.raises(OutOfStock):
        s.call("sql", "place_order", "u0001", [("p0039", 99)], s.new_order_id("sql"), DAYS * DAY_MS, None)
    assert s.m_ops.value(model="sql", op="place_order", outcome="out_of_stock") == 1
    with pytest.raises(ValueError):
        s.call("columnar", "order_history", "u0001")


def test_ids_are_per_model_and_writes_stay_in_their_model():
    s = ShopService(FakeClock(DAYS * DAY_MS))
    assert s.new_order_id("sql") == "w000001" and s.new_order_id("sql") == "w000002"
    assert s.new_order_id("wide") == "w000001"
    s.call("wide", "place_order", "u0054", [("p0058", 1)], "w000001", DAYS * DAY_MS, None)
    assert s.stores["wide"].stock("p0058") == s.stores["sql"].stock("p0058") - 1


def test_refresh_metrics_sets_the_gauges():
    s = ShopService(FakeClock(DAYS * DAY_MS))
    s.call("wide", "place_order", "u0054", [("p0058", 1)], "w000001", DAYS * DAY_MS, None)
    s.refresh_metrics()
    m = parse_prometheus_text(s.registry.expose())
    assert m['shop_orders{model="wide"}'] == 1501 and m['shop_orders{model="sql"}'] == 1500
    assert m["wide_gsi_pending_updates"] == 1  # the GSI update is still inside its lag
    assert m["document_largest_bytes"] > 0
