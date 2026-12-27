"""Unit: the price cache, and the database with its hard limit.

Author: Animesh Kumar Dubey
"""

import pytest

from metastable.cache import PriceCache
from metastable.database import Database, Row, first_rows, product_name
from metastable.loop import Loop
from tests.helpers import ONE

pytestmark = pytest.mark.unit

ROW = Row("p-001", 1_007, 21, 1)


def test_an_entry_is_fresh_then_old_then_gone():
    cache = PriceCache(ttl=10, keep_old=5)
    assert cache.fill("p-001", ROW, now=0)
    until = cache.fresh("p-001", 0).fresh_until
    assert 9 <= until <= 10  # up to a tenth shorter
    assert cache.has("p-001", until - 0.01) and not cache.has("p-001", until)
    assert cache.fresh("p-001", until) is None
    assert cache.old("p-001", until + 4.9).row is ROW and cache.old("p-001", until + 5) is None
    assert cache.old("p-002", 0) is None


def test_entries_that_came_together_do_not_leave_together():
    cache = PriceCache(ttl=100, keep_old=0)
    for n in range(20):
        cache.fill(product_name(n), Row(product_name(n), 1, 1, 1), 0)
    assert len({cache.fresh(product_name(n), 0).fresh_until for n in range(20)}) == 20


def test_a_row_from_before_a_write_is_not_taken():
    cache = PriceCache(ttl=10, keep_old=5)
    cache.fill("p-001", ROW, 0)
    cache.forget("p-001", version=3)
    assert cache.fresh("p-001", 0) is None and cache.old("p-001", 0) is None
    assert not cache.fill("p-001", Row("p-001", 1, 1, 2), 0) and not cache.has("p-001", 0)
    assert cache.fill("p-001", Row("p-001", 1, 1, 3), 0) and cache.has("p-001", 0)


def test_popularity_counts_only_products_that_exist_and_survives_a_flush():
    cache = PriceCache(ttl=10, keep_old=0)
    cache.fresh("p-001", 0)
    cache.fill("p-001", ROW, 0)
    cache.fill("p-900", None, 0)  # it does not exist, and that is worth remembering too
    for _ in range(3):
        cache.fresh("p-001", 0)
        cache.fresh("p-900", 0)
    assert cache.fresh("p-900", 0).row is None
    cache.fill("p-002", Row("p-002", 1, 1, 1), 0)
    assert cache.most_asked(5) == ["p-001", "p-002"]
    assert cache.warm_share(0) == 1.0
    assert cache.flush() == 3 and cache.warm_share(0) == 0.0 and cache.most_asked(1) == ["p-001"]


def test_flush_takes_a_share_and_an_empty_cache_has_no_warm_share():
    cache = PriceCache(ttl=10, keep_old=0)
    assert cache.warm_share(0) == 0.0
    for n in range(10):
        cache.fill(product_name(n), Row(product_name(n), 1, 1, 1), 0)
    assert cache.flush(0.3) == 3 and sum(cache.has(product_name(n), 0) for n in range(10)) == 7


def test_the_cache_has_a_size_and_the_oldest_entry_leaves():
    cache = PriceCache(ttl=10, keep_old=0, most=2)
    for n in (1, 2, 1, 3):
        cache.fill(product_name(n), Row(product_name(n), 1, 1, 1), 0)
    assert [cache.has(product_name(n), 0) for n in (1, 2, 3)] == [True, False, True]


def test_the_database_never_runs_more_than_its_limit():
    loop, rows = Loop(), []
    db = Database(loop, ONE.but(db_limit=2, query_cost=1.0))
    for n in range(5):
        assert db.query(product_name(n), rows.append, lambda: None)
    assert len(db.station.running) == 2
    loop.run_until(1.0)
    assert [r.product for r in rows] == ["p-000", "p-001"]
    loop.run_until(9)
    assert len(rows) == 5 and db.station.stats.peak_running == 2


def test_a_query_reads_its_row_when_it_begins():
    loop, rows = Loop(), []
    db = Database(loop, ONE)
    db.query("p-001", rows.append, lambda: None)
    db.query("p-001", rows.append, lambda: None)
    written = db.write("p-001", 5)  # the first query runs already, the second one waits
    loop.run_until(9)
    assert written == Row("p-001", 5, first_rows(2)["p-001"].stock, 2)
    assert [r.version for r in rows] == [1, 2]


def test_an_unknown_product_is_none():
    loop, rows = Loop(), []
    Database(loop, ONE).query("p-999", rows.append, lambda: None)
    loop.run_until(9)
    assert rows == [None]


def test_a_dead_database_tells_those_who_wait_and_refuses_the_next():
    loop, rows, lost = Loop(), [], []
    db = Database(loop, ONE)
    for _ in range(3):
        db.query("p-001", rows.append, lambda: lost.append(loop.now))
    db.die()
    assert lost == [0.0] * 3 and not db.query("p-001", rows.append, lambda: None)
    db.come_back()
    assert db.query("p-001", rows.append, lambda: None)
    loop.run_until(9)
    assert len(rows) == 1
