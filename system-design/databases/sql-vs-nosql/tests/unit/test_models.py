"""Unit tests: the four stores answer every access pattern the same way and keep the same invariants.

Each test loads the seeded dataset into a fresh store (a few milliseconds),
so one test's orders never leak into another.

Author: Animesh Kumar Dubey
"""

import json

import pytest

from sqlnosql.clock import FakeClock
from sqlnosql.cost import FailureInjector, IdempotencyKeyReused, InjectedCrash, NotFound, OutOfStock
from sqlnosql.domain import CATEGORIES, DAY_MS, DAYS, LIMITED_STOCK, generate
from sqlnosql.examples import fresh
from sqlnosql.models import MODELS, build

pytestmark = pytest.mark.unit

NOW = DAYS * DAY_MS
LIMITED = "p0039"


def _canon(x):
    return json.dumps(x, sort_keys=True)


@pytest.fixture(scope="module")
def stores():
    """One loaded store per model, read-only in the tests that use it."""
    return {m: fresh(m) for m in MODELS}


def test_dataset_is_seeded_and_consistent():
    a, b = generate(), generate()
    assert a.summary() == b.summary()
    assert [o.order_id for o in a.orders] == [o.order_id for o in b.orders]
    assert a.summary()["orders"] == 1500 and a.summary()["order_lines"] == 2616
    assert all(o.total_cents == sum(ln.qty * ln.unit_price_cents for ln in o.lines) for o in a.orders)
    stock = {p.product_id: p.stock for p in a.products}
    assert stock[LIMITED] == LIMITED_STOCK


@pytest.mark.parametrize("op,args", [
    ("order_history", ("u0000",)), ("order_history", ("u0054",)), ("order_history", ("u0299", 50)),
    ("product_page", ("p0000",)), ("product_page", ("p0058",)), ("product_page", ("p0119", 2)),
    *[("top_sellers", (c,)) for c in CATEGORIES], ("top_sellers", ("books", 20)),
    ("also_bought", ("p0000",)), ("also_bought", ("p0058",)), ("also_bought", ("p0100", 10)),
    ("revenue_report", ()),
])
def test_all_four_models_give_the_same_answer(stores, op, args):
    answers = {m: getattr(stores[m], op)(*args)[0] for m in MODELS}
    assert len({_canon(a) for a in answers.values()}) == 1, answers


def test_order_history_is_newest_first_and_limited(stores):
    for m in MODELS:
        hist, cost = stores[m].order_history("u0000")
        assert len(hist) == 5 and cost.round_trips == 1
        days = [o["day"] for o in hist]
        assert days == sorted(days, reverse=True)


def test_product_page_shows_rating_and_newest_reviews(stores):
    page = stores["sql"].product_page("p0000")[0]
    assert page["review_count"] == 74 and len(page["reviews"]) == 5
    created = [r["day"] for r in page["reviews"]]
    assert created == sorted(created, reverse=True)


@pytest.mark.parametrize("model", MODELS)
def test_place_order_takes_stock_and_shows_in_history(model):
    s = fresh(model)
    before = s.stock("p0058"), s.stock("p0001")
    result, cost = s.place_order("u0054", [("p0058", 2), ("p0001", 1)], "o-new", NOW)
    assert result["order_id"] == "o-new" and not result["duplicate"]
    assert (s.stock("p0058"), s.stock("p0001")) == (before[0] - 2, before[1] - 1)
    newest = s.order_history("u0054")[0][0]
    assert newest["order_id"] == "o-new" and newest["total_cents"] == result["total_cents"]
    assert [ln["qty"] for ln in newest["lines"]] == [2, 1]
    assert cost.writes > 0


@pytest.mark.parametrize("model", MODELS)
def test_out_of_stock_order_changes_nothing(model):
    s = fresh(model)
    before = s.stock("p0000"), s.stock(LIMITED)
    with pytest.raises(OutOfStock):
        s.place_order("u0054", [("p0000", 1), (LIMITED, LIMITED_STOCK + 1)], "o-x", NOW)
    assert (s.stock("p0000"), s.stock(LIMITED)) == before
    assert all(o["order_id"] != "o-x" for o in s.order_history("u0054", 100)[0])


@pytest.mark.parametrize("model", MODELS)
def test_the_last_units_sell_exactly_once(model):
    s = fresh(model)
    s.place_order("u0001", [(LIMITED, LIMITED_STOCK)], "o-all", NOW)
    assert s.stock(LIMITED) == 0
    with pytest.raises(OutOfStock):
        s.place_order("u0002", [(LIMITED, 1)], "o-late", NOW)
    assert s.stock(LIMITED) == 0


@pytest.mark.parametrize("model", MODELS)
def test_unknown_user_or_product_is_not_found(model):
    s = fresh(model)
    with pytest.raises(NotFound):
        s.place_order("u9999", [("p0001", 1)], "o-1", NOW)
    with pytest.raises(NotFound):
        s.place_order("u0001", [("p9999", 1)], "o-2", NOW)
    with pytest.raises(NotFound):
        s.product_page("p9999")
    assert s.stock("p0001") == fresh(model).stock("p0001")


@pytest.mark.parametrize("model", MODELS)
@pytest.mark.parametrize("items", [[], [("p0001", 0)], [("p0001", 1), ("p0001", 2)], [("p0001", 101)]])
def test_invalid_order_lines_are_refused(model, items):
    with pytest.raises(ValueError):
        fresh(model).place_order("u0001", items, "o-bad", NOW)


@pytest.mark.parametrize("model", MODELS)
def test_idempotency_key_returns_the_first_order(model):
    s = fresh(model)
    first, _ = s.place_order("u0054", [("p0058", 1)], "o-a", NOW, "key-1")
    again, _ = s.place_order("u0054", [("p0058", 1)], "o-b", NOW + 5, "key-1")
    assert again == {**first, "duplicate": True}
    ids = [o["order_id"] for o in s.order_history("u0054", 100)[0]]
    assert ids.count("o-a") == 1 and "o-b" not in ids


@pytest.mark.parametrize("model", MODELS)
def test_idempotency_key_belongs_to_one_user(model):
    s = fresh(model)
    first, _ = s.place_order("u0054", [("p0058", 1)], "o-a", NOW, "key-1")
    other, _ = s.place_order("u0001", [("p0002", 9)], "o-b", NOW + 5, "key-1")  # another user, same key
    assert not other["duplicate"] and other["order_id"] == "o-b" and other["total_cents"] != first["total_cents"]
    assert s.order_history("u0001")[0][0]["order_id"] == "o-b"


@pytest.mark.parametrize("model", MODELS)
def test_idempotency_key_reused_for_another_order_is_refused(model):
    s = fresh(model)
    s.place_order("u0054", [("p0058", 1), ("p0001", 2)], "o-a", NOW, "key-1")
    before = s.stock("p0058"), s.stock("p0001")
    with pytest.raises(IdempotencyKeyReused):
        s.place_order("u0054", [("p0058", 1), ("p0001", 3)], "o-b", NOW + 5, "key-1")
    assert (s.stock("p0058"), s.stock("p0001")) == before
    again, _ = s.place_order("u0054", [("p0001", 2), ("p0058", 1)], "o-c", NOW + 9, "key-1")  # same lines, any order
    assert again["duplicate"] and again["order_id"] == "o-a"


@pytest.mark.parametrize("model", MODELS)
def test_unknown_user_is_not_found_even_when_the_stock_is_short(model):
    with pytest.raises(NotFound):
        fresh(model).place_order("u9999", [(LIMITED, LIMITED_STOCK + 1)], "o-1", NOW)


def test_add_review_counts_the_reads_behind_the_new_average():
    # The answer holds the new rating. SQL and the graph read every review of the product
    # for it, documents and the wide model read the product that keeps the sum.
    costs = {m: fresh(m).add_review("rv-new", "u0054", "p0000", 5, NOW)[1] for m in MODELS}
    reviews = 75  # 74 and the new one
    assert costs["sql"].round_trips == 2 and costs["sql"].reads == 2 + reviews
    assert costs["graph"].round_trips == 1 and costs["graph"].reads == 2 + reviews
    assert (costs["document"].round_trips, costs["document"].serial, costs["document"].reads) == (5, 4, 3)
    assert (costs["wide"].round_trips, costs["wide"].reads) == (2, 4)


@pytest.mark.parametrize("model", MODELS)
def test_add_review_updates_the_rating(model):
    s = fresh(model)
    before = s.product_page("p0058")[0]
    out, _ = s.add_review("rv-new", "u0054", "p0058", 5, NOW)
    page = s.product_page("p0058")[0]
    assert page["review_count"] == before["review_count"] + 1 == out["review_count"]
    assert page["reviews"][0]["review_id"] == "rv-new"
    assert page["rating_avg"] == out["rating_avg"]


@pytest.mark.parametrize("model,after_writes", [(m, n) for m in MODELS for n in (1, 2, 3)])
def test_a_crash_half_way_through_an_order_leaves_nothing_behind(model, after_writes):
    fail = FailureInjector()
    s = fresh(model, fail=fail)
    before = s.stock("p0000"), s.stock("p0058")
    fail.arm(after_writes)
    with pytest.raises(InjectedCrash):
        s.place_order("u0054", [("p0000", 1), ("p0058", 1)], "o-crash", NOW)
    assert (s.stock("p0000"), s.stock("p0058")) == before
    assert all(o["order_id"] != "o-crash" for o in s.order_history("u0054", 100)[0])
    # the store still works afterwards
    s.place_order("u0054", [("p0000", 1)], "o-after", NOW)
    assert s.stock("p0000") == before[0] - 1


def test_build_rejects_an_unknown_model():
    with pytest.raises(ValueError):
        build("columnar")


def test_writes_keep_the_models_in_agreement():
    clock = FakeClock(NOW)
    stores = {m: fresh(m, clock) for m in MODELS}
    for m, s in stores.items():
        s.place_order("u0054", [("p0003", 4)], "o-1", NOW)
        s.add_review("rv-1", "u0054", "p0003", 2, NOW)
    clock.advance(1_000)  # past the wide model's GSI lag
    for op, args in (("top_sellers", ("books",)), ("product_page", ("p0003",)), ("order_history", ("u0054",)),
                     ("also_bought", ("p0003",)), ("revenue_report", ())):
        answers = {_canon(getattr(s, op)(*args)[0]) for s in stores.values()}
        assert len(answers) == 1, op
