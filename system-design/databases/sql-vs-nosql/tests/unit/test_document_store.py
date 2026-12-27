"""Unit tests for the document model: the collection engine and the shop design built on it.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.cost import DocumentTooLarge, FailureInjector, InjectedCrash, OutOfStock
from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.examples import fresh
from sqlnosql.models.document import Collection, DuplicateKey, Index, doc_size

pytestmark = pytest.mark.unit

NOW = DAYS * DAY_MS


def _orders():
    return Collection("orders", (Index("by_user", "user_id", lambda d: d["created_ms"]),
                                 Index("by_product", "lines.product_id", lambda d: d["created_ms"]),
                                 Index("by_key", "key", lambda d: 0, unique=True)))


def test_find_uses_the_index_in_order_and_multikey_on_arrays():
    c = _orders()
    c.insert({"_id": "o1", "user_id": "u1", "created_ms": 10, "key": "a", "lines": [{"product_id": "p1"}]})
    c.insert({"_id": "o2", "user_id": "u1", "created_ms": 30, "key": "b",
              "lines": [{"product_id": "p1"}, {"product_id": "p2"}]})
    c.insert({"_id": "o3", "user_id": "u2", "created_ms": 20, "key": "c", "lines": [{"product_id": "p2"}]})
    assert [d["_id"] for d in c.find("by_user", "u1", descending=True)] == ["o2", "o1"]
    assert [d["_id"] for d in c.find("by_product", "p2")] == ["o3", "o2"]
    assert [d["_id"] for d in c.find("by_user", "u1", limit=1)] == ["o1"]


def test_unique_index_and_id_refuse_duplicates():
    c = _orders()
    c.insert({"_id": "o1", "user_id": "u1", "created_ms": 1, "key": "k", "lines": []})
    with pytest.raises(DuplicateKey):
        c.insert({"_id": "o1", "user_id": "u1", "created_ms": 2, "key": "other", "lines": []})
    with pytest.raises(DuplicateKey):
        c.insert({"_id": "o2", "user_id": "u1", "created_ms": 2, "key": "k", "lines": []})
    assert len(c.docs) == 1


def test_reads_return_copies():
    c = Collection("x")
    c.insert({"_id": "a", "n": 1})
    d = c.get("a")
    d["n"] = 99
    assert c.get("a")["n"] == 1


def test_update_is_a_compare_and_set():
    c = Collection("products")
    c.insert({"_id": "p1", "stock": 2, "rating": {"sum": 0, "count": 0}})
    assert c.update("p1", {"$inc": {"stock": -2}}, {"stock": ("$gte", 2)})["stock"] == 0
    assert c.update("p1", {"$inc": {"stock": -1}}, {"stock": ("$gte", 1)}) is None  # condition failed
    assert c.get("p1")["stock"] == 0
    c.update("p1", {"$inc": {"rating.sum": 5, "rating.count": 1}, "$set": {"name": "x"}})
    assert c.get("p1")["rating"] == {"sum": 5, "count": 1} and c.get("p1")["name"] == "x"
    assert c.update("missing", {"$set": {"a": 1}}) is None


def test_push_with_sort_and_slice_keeps_a_bounded_subset():
    c = Collection("products")
    c.insert({"_id": "p1", "recent": []})
    for i in range(8):
        c.update("p1", {"$push": {"recent": {"$each": [{"review_id": f"r{i}", "t": i}],
                                             "$sort": {"t": -1}, "$slice": 5}}})
    assert [r["t"] for r in c.get("p1")["recent"]] == [7, 6, 5, 4, 3]


def test_document_size_limit():
    c = Collection("users", max_bytes=200)
    c.insert({"_id": "u1", "orders": []})
    with pytest.raises(DocumentTooLarge):
        for i in range(100):
            c.update("u1", {"$push": {"orders": {"$each": [{"id": i, "pad": "x" * 20}]}}})
    assert doc_size(c.get("u1")) <= 200  # the failed update left the last good version


def test_order_writes_the_product_documents_too():
    s = fresh("document")
    before = s.products.get("p0058")
    _, cost = s.place_order("u0054", [("p0058", 2)], "o1", NOW)
    after = s.products.get("p0058")
    assert after["stock"] == before["stock"] - 2 and after["units_sold"] == before["units_sold"] + 2
    assert cost.txn and cost.writes == 2  # the product and the order


def test_order_lines_keep_a_snapshot_of_the_product():
    s = fresh("document")
    s.place_order("u0054", [("p0058", 1)], "o1", NOW)
    s.rename_product("p0058", "Renamed")
    line = s.order_history("u0054")[0][0]["lines"][0]
    assert line["name"] != "Renamed"  # the order keeps the name it was sold under
    assert s.product_page("p0058")[0]["name"] == "Renamed"


def test_product_document_holds_only_the_newest_reviews():
    s = fresh("document")
    doc = s.products.get("p0000")
    assert len(doc["recent_reviews"]) == 5 and doc["rating"]["count"] == 74


def test_without_transactions_a_crash_leaks_stock_and_compensation_fixes_failures():
    fail = FailureInjector()
    s = fresh("document", transactions=False, fail=fail)
    before = s.stock("p0000")
    with pytest.raises(OutOfStock):  # the second line fails: the first one is compensated
        s.place_order("u0054", [("p0000", 1), ("p0039", 21)], "o0", NOW)
    assert s.stock("p0000") == before and s.products.get("p0000")["units_sold"] == fresh(
        "document").products.get("p0000")["units_sold"]
    fail.arm(1)
    with pytest.raises(InjectedCrash):
        s.place_order("u0054", [("p0000", 1), ("p0058", 1)], "o1", NOW)
    assert s.stock("p0000") == before - 1  # nobody put the unit back


def test_lazy_migration_upgrades_documents_as_they_are_read():
    s = fresh("document")
    s.start_migration()
    assert s.migrated == 0
    page = s.product_page("p0001")[0]
    assert s.migrated == 1 and s.products.get("p0001")["schema_version"] == 2
    assert page == fresh("document").product_page("p0001")[0]  # readers see the same page
    s.product_page("p0001")
    assert s.migrated == 1


@pytest.mark.parametrize("transactions", [True, False])
def test_order_document_over_the_size_limit_puts_the_stock_back(transactions):
    s = fresh("document", transactions=transactions)
    s.rename_product("p0000", "x" * 15_600)  # the product still fits, an order with this snapshot does not
    items = [(f"p{i:04d}", 1) for i in range(10)]
    before = [s.stock(p) for p, _ in items]
    with pytest.raises(DocumentTooLarge):
        s.place_order("u0054", items, "o-big", NOW)
    assert [s.stock(p) for p, _ in items] == before and s.orders.get("o-big") is None
    s.place_order("u0054", [("p0001", 1)], "o-next", NOW)  # no transaction was left open
    assert s.stock("p0001") == before[1] - 1


@pytest.mark.parametrize("transactions,kept", [(True, 0), (False, 1)])
def test_crash_between_a_review_and_the_rating(transactions, kept):
    fail = FailureInjector()
    s = fresh("document", transactions=transactions, fail=fail)
    count = s.product_page("p0058")[0]["review_count"]
    fail.arm(1)
    with pytest.raises(InjectedCrash):
        s.add_review("rx", "u0054", "p0058", 5, NOW)
    assert (s.reviews.get("rx") is not None) == bool(kept)  # without a transaction the review stays, uncounted
    assert s.product_page("p0058")[0]["review_count"] == count


@pytest.mark.parametrize("transactions", [True, False])
def test_refused_rating_update_takes_the_review_back(transactions):
    s = fresh("document", transactions=transactions)
    s.products.max_bytes = doc_size(s.products.get("p0100"))  # the summary has no room for one more review
    with pytest.raises(DocumentTooLarge):
        s.add_review("rx", "u0054", "p0100", 5, NOW)
    assert s.reviews.get("rx") is None
