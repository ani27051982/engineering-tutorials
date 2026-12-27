"""Regression: named bugs that each model invites, pinned so they cannot come back.

Each test name says what goes wrong; the body shows the bug happening in the
naive version and not in the one the lesson ships.

Author: Animesh Kumar Dubey
"""

import json
import subprocess
import sys
from pathlib import Path

import pytest

from sqlnosql.clock import FakeClock
from sqlnosql.cost import FailureInjector, InjectedCrash
from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.examples import consistency, dataset, fresh
from sqlnosql.models.document import Collection, DocumentTooLarge
from sqlnosql.models.wide import Table
from sqlnosql.sharded_sql import ShardedSql

pytestmark = pytest.mark.regression

NOW = DAYS * DAY_MS


def test_merging_each_shards_top_n_undercounts_units():
    sh = ShardedSql(16)
    sh.load(dataset())
    right, _ = sh.top_sellers("books")
    wrong, _ = sh.top_sellers("books", merge="per_shard_top_n")
    assert right == fresh("sql").top_sellers("books")[0]
    assert [r["units"] for r in wrong] != [r["units"] for r in right]
    assert all(w["units"] <= r["units"] for w, r in zip(wrong, right))  # partial sums only ever lose units


def test_gsi_read_misses_a_write_made_inside_the_lag():
    clock = FakeClock(NOW)
    w = fresh("wide", clock, gsi_lag_ms=100)
    w.add_product("p9000", "New", "garden", 100, 10)
    w.place_order("u0054", [("p9000", 9)], "o1", NOW)
    clock.advance(99)
    assert "p9000" not in {r["product_id"] for r in w.top_sellers("garden", 50)[0]}
    clock.advance(1)
    assert "p9000" in {r["product_id"] for r in w.top_sellers("garden", 50)[0]}


def test_document_store_without_transactions_leaks_stock_on_crash():
    for transactions, leaked in ((False, 1), (True, 0)):
        fail = FailureInjector()
        s = fresh("document", transactions=transactions, fail=fail)
        before = s.stock("p0000")
        fail.arm(1)
        with pytest.raises(InjectedCrash):
            s.place_order("u0054", [("p0000", 1), ("p0058", 1)], "o1", NOW)
        assert before - s.stock("p0000") == leaked


def test_read_modify_write_oversells_the_last_unit():
    race = consistency()["last_unit_race"]
    assert race["read_modify_write"]["units_sold"] == 2  # one unit, two buyers served
    assert race["conditional"]["units_sold"] == 1


def test_lost_update_without_version_condition():
    lost = consistency()["lost_update"]
    assert lost["read_modify_write"]["counted"] < lost["read_modify_write"]["updates"]
    assert lost["versioned"]["counted"] == lost["versioned"]["updates"]


def test_routing_hash_must_not_use_pythons_randomised_hash():
    code = ("from sqlnosql.partitioning import HashRing, node_names;"
            "r = HashRing(node_names(16)); print([r.owner(f'u:u{i:04d}') for i in range(50)])")
    outs = {subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True,
                           env={"PYTHONHASHSEED": seed, "PYTHONPATH": "."}).stdout for seed in ("1", "2")}
    assert len(outs) == 1  # two processes with different hash seeds route every key the same way


def test_single_report_partition_is_throttled_in_a_flash_sale():
    golden = json.loads((Path(__file__).parent / "golden" / "load_simulation.json").read_text())
    rows = {(r["name"], r["nodes"]): r for r in golden["rows"]}
    assert all(rows[("wide, bad keys", n)]["throttled"] > 0 for n in (1, 4, 16))
    # Suffixes cut it to a tenth. What is left is one category's index partition with the best seller in it.
    assert all(rows[("wide", n)]["throttled"] * 5 < rows[("wide, bad keys", n)]["throttled"] for n in (1, 4, 16))
    assert rows[("wide", 16)]["hottest_partition"].startswith("GSI1#CAT#")
    assert rows[("wide, bad keys", 16)]["hottest_partition"].startswith("DAY#")


def test_throttled_orders_are_counted_once_however_many_partitions_are_full():
    golden = json.loads((Path(__file__).parent / "golden" / "scaling.json").read_text())
    runs = {r["design"]: r for r in golden["hot_partition"]["runs"]}
    single = runs["feed in one partition per day, GSI by category"]
    # 1,000 units a second at 2 units a write: 500 of the 3,000 orders fit into the one feed partition.
    assert single["throttled_orders"] == 3_000 - 500 and single["hottest_partition_units_per_s"] == 6_000
    assert all(r["throttled_orders"] <= r["orders"] for r in runs.values())


def test_embedding_an_unbounded_array_hits_the_document_size_limit():
    users = Collection("users", max_bytes=16_384)
    users.insert({"_id": "u0000", "orders": []})
    with pytest.raises(DocumentTooLarge):
        for i in range(1_000):
            users.update("u0000", {"$push": {"orders": {"$each": [{"order_id": f"o{i:06d}", "lines": [
                {"product_id": "p0000", "qty": 1, "unit_price_cents": 1999}] * 2}]}}})


def test_retry_without_idempotency_key_places_the_order_twice():
    for model in ("sql", "document", "wide", "graph"):
        s = fresh(model)
        s.place_order("u0054", [("p0058", 1)], "a", NOW)
        s.place_order("u0054", [("p0058", 1)], "b", NOW + 1)  # the "same" order retried, no key
        keyed = fresh(model)
        keyed.place_order("u0054", [("p0058", 1)], "a", NOW, "k")
        keyed.place_order("u0054", [("p0058", 1)], "b", NOW + 1, "k")
        assert fresh(model).stock("p0058") - s.stock("p0058") == 2
        assert fresh(model).stock("p0058") - keyed.stock("p0058") == 1


def test_coordinator_crash_must_not_be_resolved_by_guessing():
    sh = ShardedSql(4)
    sh.load(dataset())
    home = sh.user_shard("u0054")
    remote = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) != home)
    before = sh.stock(remote)
    with pytest.raises(Exception):
        sh.place_order("u0054", [(remote, 1)], "o1", NOW, crash_after_decision=True)
    assert set(sh.recover().values()) == {"commit"}  # the logged decision wins, on every participant
    assert sh.has_order("u0054", "o1") and sh.stock(remote) == before - 1


def test_wide_key_with_no_condition_lets_two_writers_overwrite_each_other():
    t = Table("t")
    t.put({"pk": "IDEMP#k", "sk": "IDEMP", "order_id": "a"})
    t.put({"pk": "IDEMP#k", "sk": "IDEMP", "order_id": "b"})  # no attribute_not_exists condition
    assert t.get("IDEMP#k", "IDEMP")["order_id"] == "b"  # the first order's key was silently lost
    s = fresh("wide")
    s.place_order("u0054", [("p0058", 1)], "a", NOW, "k")
    again, _ = s.place_order("u0054", [("p0058", 1)], "b", NOW, "k")
    assert again["order_id"] == "a"
