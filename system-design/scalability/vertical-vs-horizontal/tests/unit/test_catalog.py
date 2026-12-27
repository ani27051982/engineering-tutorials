"""Unit tests for the catalogue: striped locks, all-or-nothing orders, cached reads.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from scaling.cache import LocalCache
from scaling.catalog import Catalog, OutOfStock, StripedLocks, UnknownProduct, stripe_of
from scaling.clock import FakeClock
from scaling.store import ReplicatedStore

pytestmark = pytest.mark.unit


def make(stripes=64, cache=True, lags=(0.0,)):
    clock = FakeClock(1_000)
    store = ReplicatedStore(clock, lags)
    c = LocalCache(100, 1_000, clock) if cache else None
    return Catalog(store, stripes=stripes, cache=c), clock


def test_stripe_of_is_stable_and_in_range():
    assert stripe_of("p0001", 64) == stripe_of("p0001", 64)
    assert all(0 <= stripe_of(f"p{i}", 16) < 16 for i in range(200))
    assert stripe_of("anything", 1) == 0
    assert len({stripe_of(f"p{i}", 16) for i in range(200)}) == 16


def test_locks_are_taken_in_sorted_order_once_per_stripe():
    locks = StripedLocks(8)
    keys = [f"k{i}" for i in range(40)]
    idx = locks.indexes(keys)
    assert idx == sorted(set(idx))
    with locks.hold(keys) as waited:
        assert waited == 0.0
    assert locks.acquired == len(idx) and locks.contended == 0
    assert StripedLocks(0).indexes(keys) == []
    with pytest.raises(ValueError):
        StripedLocks(-1)


def test_order_reserves_stock_and_invalidates_the_cache():
    cat, _ = make()
    cat.put_product("a", "A", 100, 5)
    cat.get_product("a")  # warm the cache
    assert "a" in cat.cache
    order = cat.place_order([("a", 2), ("a", 1)])
    assert order.items == [("a", 3)]
    assert order.order_id == "ord-0000002" and order.lsn == 2  # named after its log entry
    assert "a" not in cat.cache
    assert cat.get_product("a", "primary")[0]["stock"] == 2


def test_order_is_all_or_nothing():
    cat, _ = make()
    cat.put_product("a", "A", 100, 5)
    cat.put_product("b", "B", 100, 1)
    with pytest.raises(OutOfStock):
        cat.place_order([("a", 2), ("b", 2)])
    assert cat.get_product("a", "primary")[0]["stock"] == 5
    with pytest.raises(UnknownProduct):
        cat.place_order([("a", 1), ("zzz", 1)])
    assert cat.get_product("a", "primary")[0]["stock"] == 5
    with pytest.raises(ValueError):
        cat.place_order([("a", 0)])
    with pytest.raises(ValueError):
        cat.place_order([])


def test_eventual_read_uses_the_cache_and_other_policies_do_not():
    cat, clock = make()
    cat.put_product("a", "A", 100, 5)
    clock.advance(10)
    _, source, _ = cat.get_product("a")
    assert source == "replica-0"
    assert cat.get_product("a")[1] == "cache"
    assert cat.get_product("a", "primary")[1] == "primary"
    assert cat.get_product("missing") == (None, "replica-0", 0)


def test_concurrent_orders_with_threads_never_oversell():
    cat, _ = make(stripes=4, cache=False)
    for p in "abcd":
        cat.put_product(p, p, 1, 50)
    sold = []
    errors = []

    def buyer(i):
        for j in range(40):
            items = [("abcd"[(i + j) % 4], 1), ("abcd"[(i + j + 1) % 4], 1)]
            try:
                cat.place_order(items)
                sold.append(2)
            except OutOfStock:
                errors.append(1)

    threads = [threading.Thread(target=buyer, args=(i,)) for i in range(6)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=10)
    assert not any(t.is_alive() for t in threads), "deadlock: a buyer never finished"
    left = sum(cat.get_product(p, "primary")[0]["stock"] for p in "abcd")
    assert left == 200 - sum(sold)
    assert left >= 0 and errors


def test_edit_keeps_what_it_does_not_name():
    cat, _ = make()
    with pytest.raises(ValueError):
        cat.edit_product("a", 100)  # a new product needs a stock
    assert cat.edit_product("a", 100, stock=5) == ({"id": "a", "name": "a", "price_cents": 100, "stock": 5}, 1)
    cat.place_order([("a", 2)])
    assert cat.edit_product("a", 90, "lamp")[0] == {"id": "a", "name": "lamp", "price_cents": 90, "stock": 3}
    assert cat.edit_product("a", 80)[0]["name"] == "lamp"
    with pytest.raises(ValueError):
        cat.edit_product("a", -1)


def test_busy_tells_whether_an_order_would_wait():
    locks = StripedLocks(8)
    assert not locks.busy(["p0"])
    with locks.hold(["p0"]):
        assert locks.busy(["p0"]) and not locks.busy(["p1"])
    assert not StripedLocks(0).busy(["p0"])
