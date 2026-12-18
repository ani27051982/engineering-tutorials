"""Unit tests for the wide-column model: table, GSI with lag, transactions, key design.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.clock import FakeClock
from sqlnosql.cost import ConditionFailed, Cost, OutOfStock
from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.examples import fresh
from sqlnosql.models.wide import MAX_TXN_ITEMS, GlobalSecondaryIndex, Table

pytestmark = pytest.mark.unit

NOW = DAYS * DAY_MS


def test_query_reads_one_partition_in_sort_key_order():
    t = Table("t")
    for sk in ("ORDER#3", "ORDER#1", "PROFILE", "ORDER#2", "BOUGHT#p1"):
        t.put({"pk": "USER#u1", "sk": sk})
    t.put({"pk": "USER#u2", "sk": "ORDER#9"})
    assert [i["sk"] for i in t.query("USER#u1", "ORDER#")] == ["ORDER#1", "ORDER#2", "ORDER#3"]
    assert [i["sk"] for i in t.query("USER#u1", "ORDER#", forward=False, limit=2)] == ["ORDER#3", "ORDER#2"]
    assert [i["sk"] for i in t.query("USER#u1", start="ORDER#2")] == ["ORDER#2", "ORDER#3", "PROFILE"]
    assert t.query("USER#nobody") == []


def test_meta_sorts_after_reviews_so_one_backward_query_gets_both():
    t = Table("t")
    t.put({"pk": "PRODUCT#p", "sk": "~META"})
    for i in range(3):
        t.put({"pk": "PRODUCT#p", "sk": f"REVIEW#{i:013d}#r{i}"})
    got = t.query("PRODUCT#p", start="REVIEW#", forward=False, limit=3)
    assert [i["sk"] for i in got] == ["~META", "REVIEW#0000000000002#r2", "REVIEW#0000000000001#r1"]


def test_conditional_put_and_delete():
    t = Table("t")
    t.put({"pk": "a", "sk": "1", "v": 1}, lambda old: old is None)
    with pytest.raises(ConditionFailed):
        t.put({"pk": "a", "sk": "1", "v": 2}, lambda old: old is None)
    assert t.get("a", "1")["v"] == 1
    assert t.delete("a", "1")["v"] == 1 and t.get("a", "1") is None and t.query("a") == []


def test_gsi_applies_writes_only_after_the_lag():
    clock = FakeClock(0)
    gsi = GlobalSecondaryIndex("G", "gpk", "gsk", clock, lag_ms=100)
    gsi.enqueue(("P#1", "~META"), {"gpk": "CAT#x", "gsk": "5", "v": 1})
    assert gsi.pump() == 1 and gsi.table.query("CAT#x") == []
    clock.advance(100)
    assert gsi.pump() == 0 and [i["v"] for i in gsi.table.query("CAT#x")] == [1]
    gsi.enqueue(("P#1", "~META"), {"gsk": "6", "v": 2})  # no gpk any more: leaves the sparse index
    gsi.catch_up()
    assert gsi.table.query("CAT#x") == []


def test_transaction_is_all_or_nothing_and_capped():
    s = fresh("wide")
    cost = Cost("wide", "t")
    with pytest.raises(ConditionFailed):
        s.transact_write(cost, [({"pk": "X#1", "sk": "a"}, None), ({"pk": "X#2", "sk": "b"}, lambda old: False)])
    assert s.table.get("X#1", "a") is None
    with pytest.raises(ValueError):
        s.transact_write(Cost("wide", "t"), [({"pk": f"X#{i}", "sk": "a"}, None) for i in range(MAX_TXN_ITEMS + 1)])


def test_place_order_is_one_transaction_with_stock_conditions():
    s = fresh("wide")
    _, cost = s.place_order("u0054", [("p0058", 1), ("p0001", 1)], "o1", NOW)
    assert cost.txn and cost.round_trips == 3  # GetItem + BatchGet in parallel, then the transaction
    assert cost.serial == 2
    with pytest.raises(OutOfStock) as e:
        s.place_order("u0054", [("p0001", 1), ("p0039", 21)], "o2", NOW)
    assert e.value.product_id == "p0039"


def test_top_sellers_read_the_gsi_and_miss_writes_inside_the_lag():
    clock = FakeClock(NOW)
    s = fresh("wide", clock, gsi_lag_ms=100)
    s.add_product("p9000", "New", "garden", 100, 10)
    s.place_order("u0054", [("p9000", 9)], "o1", NOW)
    assert all(r["product_id"] != "p9000" for r in s.top_sellers("garden", 50)[0])
    assert s.stock("p9000") == 1  # the base table is up to date at once
    clock.advance(100)
    assert any(r["product_id"] == "p9000" and r["units"] == 9 for r in s.top_sellers("garden", 50)[0])


def test_unsold_products_are_not_in_the_sparse_gsi():
    s = fresh("wide")
    s.add_product("p9001", "Nobody bought me", "toys", 100, 10)
    s.gsi.catch_up()
    assert all(i["product_id"] != "p9001" for i in s.gsi.table.scan())


@pytest.mark.parametrize("shards", [1, 2, 4, 8])
def test_write_sharded_gsi_gives_the_same_top_sellers(shards):
    s = fresh("wide", gsi_shards=shards)
    ref = fresh("sql")
    for cat in ("books", "toys"):
        got, cost = s.top_sellers(cat)
        assert got == ref.top_sellers(cat)[0]
        assert cost.round_trips == shards and cost.serial == 1


@pytest.mark.parametrize("feed", ["single", "sharded", "scan"])
def test_every_report_feed_gives_the_same_report(feed):
    s = fresh("wide", report_feed=feed)
    s.place_order("u0054", [("p0058", 2)], "o1", NOW)
    ref = fresh("sql")
    ref.place_order("u0054", [("p0058", 2)], "o1", NOW)
    got, cost = s.revenue_report()
    assert got == ref.revenue_report()[0]
    assert cost.scatter == (feed == "scan")


def test_feed_partition_design_decides_the_hottest_key():
    single = fresh("wide", report_feed="single")
    sharded = fresh("wide", report_feed="sharded")
    _, c1 = single.place_order("u0054", [("p0058", 1)], "o1", NOW)
    _, c2 = sharded.place_order("u0054", [("p0058", 1)], "o1", NOW)
    assert f"DAY#{DAYS}" in c1.touched
    assert any(k.startswith(f"DAY#{DAYS}#") for k in c2.touched)


def test_also_bought_is_one_query_plus_one_per_buyer():
    s = fresh("wide")
    buyers = len(s.table.query("BUYERS#p0058"))
    _, cost = s.also_bought("p0058")
    assert cost.round_trips == 1 + buyers


def test_backfill_writes_every_product():
    s = fresh("wide")
    cost = s.backfill("currency", "EUR")
    assert cost.writes == 120 and cost.scatter
    assert s.table.get("PRODUCT#p0001", "~META")["currency"] == "EUR"
