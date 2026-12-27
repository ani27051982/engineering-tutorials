"""Unit: the price service with its cache, its queries, warming and writes.

Author: Animesh Kumar Dubey
"""

import pytest

from tests.helpers import TINY, ask_price, small_shop

pytestmark = pytest.mark.unit


def test_a_miss_asks_the_database_and_the_next_one_is_a_hit():
    shop = small_shop()
    first = ask_price(shop.prices)
    shop.loop.run_until(0.6)
    assert first.statuses == ["ok"] and first[0].row.price_cents == 1_007
    second = ask_price(shop.prices)
    shop.loop.run_until(0.7)
    assert second.statuses == ["ok"] and shop.prices.count["queries"] == 1 and shop.prices.count["hits"] == 1


def test_a_product_that_does_not_exist_is_remembered_as_well():
    shop = small_shop()
    for _ in range(2):
        answers = ask_price(shop.prices, "p-999")
        shop.loop.run_until(shop.loop.now + 1)
        assert answers.statuses == ["no_such_product"] and answers[0].row is None
    assert shop.prices.count["queries"] == 1


def slow_database(**changes):
    """The database stops; the price service waits 0.8 s for a row."""
    shop = small_shop(**changes)
    shop.database.station.take_workers(1.0)
    return shop


def test_a_row_that_comes_late_is_thrown_away_as_usual():
    shop = slow_database()
    answers = ask_price(shop.prices)
    shop.loop.run_until(1.0)
    assert answers.statuses == ["database"]
    shop.database.station.take_workers(0.0)
    shop.loop.run_until(2.0)
    assert shop.prices.count["late_rows"] == 1 and not shop.prices.cache.has("p-001", 2.0)


def test_a_row_that_comes_late_fills_the_cache_if_told_so():
    shop = slow_database(late_fill=True)
    ask_price(shop.prices)
    shop.loop.run_until(1.0)
    shop.database.station.take_workers(0.0)
    shop.loop.run_until(2.0)
    assert shop.prices.cache.has("p-001", 2.0)


def test_one_fetch_is_shared_and_each_caller_waits_for_their_own_time():
    shop = slow_database(one_fetch=True, price_cost=TINY)
    first = ask_price(shop.prices)
    shop.loop.run_until(0.5)
    second = ask_price(shop.prices)
    shop.loop.run_until(1.0)
    assert first.statuses == ["database"] and second.statuses == []
    shop.database.station.take_workers(0.0)
    shop.loop.run_until(1.31)
    assert second.statuses == ["database"]  # it had to wait 0.8 s as well, and the query takes 0.5 s
    shop.loop.run_until(2.0)
    assert shop.prices.count["queries"] == 1


def test_a_joined_fetch_answers_everybody_at_once():
    shop = small_shop(one_fetch=True, price_cost=TINY)
    answers = [ask_price(shop.prices) for _ in range(3)]
    shop.loop.run_until(0.51)
    assert [a.statuses for a in answers] == [["ok"]] * 3 and shop.prices.count["queries"] == 1


def test_a_fetch_that_everybody_has_left_is_not_joined_unless_its_row_is_kept():
    for keep, queries in ((False, 2), (True, 1)):
        shop = slow_database(one_fetch=True, late_fill=keep, price_cost=TINY)
        ask_price(shop.prices)
        shop.loop.run_until(1.0)
        ask_price(shop.prices)
        shop.loop.run_until(1.1)
        assert shop.prices.count["queries"] == queries


def test_an_old_price_is_better_than_none():
    shop = small_shop(serve_old=60.0, ttl=1.0)
    ask_price(shop.prices)
    shop.loop.run_until(2.0)
    shop.database.station.take_workers(1.0)
    patient = ask_price(shop.prices)
    shop.loop.run_until(2.3)
    assert patient.statuses == []  # the database gets its 0.4 s first
    shop.loop.run_until(2.6)
    assert patient.statuses == ["ok"] and patient[0].old and shop.prices.count["old"] == 1
    shop.database.die()
    refused = ask_price(shop.prices)
    shop.loop.run_until(3.0)
    assert refused.statuses == ["ok"] and refused[0].old and shop.prices.count["old"] == 2


def test_whoever_has_an_old_price_does_not_get_the_new_one_as_well():
    """Bug that this keeps away: the reply stayed on the list of the query, and the row was sent as a second answer."""
    shop = small_shop(serve_old=60.0, ttl=1.0)
    ask_price(shop.prices)
    shop.loop.run_until(2.0)
    shop.database.station.take_workers(1.0)
    answers = ask_price(shop.prices)
    shop.loop.run_until(2.6)
    shop.database.station.take_workers(0.0)
    shop.loop.run_until(9.0)
    assert answers.statuses == ["ok"] and answers[0].old and shop.prices.count["late_rows"] == 1


def test_without_an_old_price_there_is_none():
    shop = slow_database(serve_old=60.0)
    answers = ask_price(shop.prices)
    shop.loop.run_until(2.0)
    assert answers.statuses == ["database"]


def test_a_dead_database_is_an_answer_and_not_a_silence():
    shop = small_shop()
    waiting = ask_price(shop.prices)
    shop.loop.run_until(0.2)
    shop.database.die()
    assert waiting.statuses == ["database"]


def test_a_full_line_answers_busy_and_a_late_one_dropped():
    shop = small_shop(queue_cap=0.1)  # one may wait
    answers = [ask_price(shop.prices) for _ in range(3)]
    assert [a.statuses for a in answers] == [[], [], ["busy"]]
    shop = small_shop(pass_deadline=True)
    late = [ask_price(shop.prices, left=0.15) for _ in range(2)]
    shop.loop.run_until(1.0)
    assert late[1].statuses == ["dropped"]


def test_a_service_that_is_not_told_the_deadline_guesses():
    for told, dropped in (({"drop_expired": True}, 1), ({"pass_deadline": True}, 0), ({}, 0)):
        shop = small_shop(attempt_timeout=0.15, **told)
        answers = [ask_price(shop.prices) for _ in range(2)]
        shop.loop.run_until(5.0)
        assert sum(a.statuses == ["dropped"] for a in answers) == dropped


def test_warming_loads_the_popular_ones_a_few_at_a_time():
    shop = small_shop(db_limit=5)
    cache = shop.prices.cache
    for n, asked in ((1, 9), (2, 8), (3, 7), (4, 6)):
        cache.asked[f"p-00{n}"] = asked
    cache.fill("p-001", shop.database.rows["p-001"], 0.0)
    assert shop.prices.warm(popular=3, lanes=1) == 1  # one of two is on its way, one has not been asked for
    assert len(shop.database.station.running) == 1
    assert shop.prices.warm(popular=3, lanes=1) == 1  # asked again at once, and the one on its way is not counted again
    shop.loop.run_until(1.1)
    assert [cache.has(f"p-00{n}", 1.1) for n in (1, 2, 3, 4)] == [True, True, True, False]


def test_warming_skips_what_has_come_by_itself_and_stops_at_a_full_line():
    shop = small_shop(one_fetch=True, price_cost=TINY, queue_cap=0.5)
    for n in (1, 2, 3):
        shop.prices.cache.asked[f"p-00{n}"] = 10 - n
    ask_price(shop.prices, "p-001")
    shop.loop.run_until(0.1)
    # p-001 is on its way, one query may wait, and the third one may not. It is still to be asked for.
    assert shop.prices.warm(popular=3, lanes=3) == 1
    shop.loop.run_until(0.2)
    assert shop.prices.count["queries"] == 2
    shop.prices.warm(popular=3, lanes=1)
    shop.loop.run_until(9.0)
    assert shop.prices.cache.warm_share(9.0) == 1.0


def test_a_restart_tells_everybody_and_empties_everything():
    shop = small_shop()
    ask_price(shop.prices, "p-001")
    shop.loop.run_until(1.0)
    fetching, waiting, behind = (ask_price(shop.prices, f"p-00{n}") for n in (2, 3, 4))
    shop.loop.run_until(1.15)
    shop.prices.restart()
    assert [a.statuses for a in (fetching, waiting, behind)] == [["database"], ["dropped"], ["dropped"]]
    assert not shop.prices.cache.has("p-001", 1.15)


def test_a_restart_forgets_what_was_to_be_warmed():
    shop = small_shop()
    for n in (1, 2, 3):
        shop.prices.cache.asked[f"p-00{n}"] = 10 - n
    assert shop.prices.warm(popular=3, lanes=1) == 2
    shop.prices.restart()
    assert shop.prices._warming == 0 and not shop.prices._wanted
    shop.database.station.empty()
    ask_price(shop.prices, "p-009")
    shop.loop.run_until(9.0)
    assert shop.prices.count["queries"] == 2 and not shop.prices.cache.has("p-002", 9.0)
    assert shop.prices.warm(popular=2, lanes=1) == 1 and shop.prices._warming == 1  # and it can be begun again


def test_warming_leaves_out_what_a_customer_asks_for_while_it_waits_for_its_turn():
    shop = small_shop(price_cost=TINY, db_limit=2)
    shop.prices.cache.asked.update({"p-001": 9, "p-002": 8})
    shop.prices.warm(popular=2, lanes=1)
    ask_price(shop.prices, "p-002")
    shop.loop.run_until(0.6)
    assert shop.prices.count["queries"] == 2 and shop.prices.cache.has("p-002", 0.6)


def test_a_new_price_is_what_everybody_gets_who_asks_after_it():
    shop = small_shop(one_fetch=True, late_fill=True, price_cost=TINY, db_limit=2)
    before = ask_price(shop.prices)
    shop.loop.run_until(0.2)
    shop.prices.set_price("p-001", 5)
    after = ask_price(shop.prices)
    shop.loop.run_until(5.0)
    assert before[0].row.version == 1 and after[0].row.price_cents == 5
    assert shop.prices.cache.fresh("p-001", 5.0).row.version == 2
