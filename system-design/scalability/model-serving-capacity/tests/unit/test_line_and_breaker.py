"""Unit: whose turn it is, and the breaker in front of each server.

Author: Animesh Kumar Dubey
"""

from dataclasses import dataclass

import pytest

from serving.breaker import Breaker
from serving.line import AWAY, FairLine

pytestmark = pytest.mark.unit


@dataclass(eq=False)
class One:
    customer: str
    name: str = ""
    kind: str = "chat"


def line_of(*items, fair=True, chat_first=True, job_turn=10):
    line = FairLine(fair, chat_first, job_turn)
    for item in items:
        line.come(item.customer)
        line.put(item)
    return line


def take_all(line, cost=lambda item: 1.0, can=lambda item: True):
    order = []
    while (item := line.take(can)) is not None:
        order.append(item.name)
        line.charge(item.customer, cost(item))
    return order


def test_first_come_first_served_gives_every_place_to_the_one_who_sends_most():
    items = [One("big", f"b{n}") for n in range(4)] + [One("mia", "m0")]
    assert take_all(line_of(*items, fair=False)) == ["b0", "b1", "b2", "b3", "m0"]


def test_a_fair_line_goes_by_what_the_servers_have_worked_for_each_customer():
    items = [One("big", f"b{n}") for n in range(4)] + [One("mia", f"m{n}") for n in range(4)]
    assert take_all(line_of(*items)) == ["b0", "m0", "b1", "m1", "b2", "m2", "b3", "m3"]
    # The same number of requests, but each of one customer costs three times as much.
    costly = take_all(line_of(*items), cost=lambda item: 3.0 if item.customer == "big" else 1.0)
    assert costly == ["b0", "m0", "m1", "m2", "b1", "m3", "b2", "b3"]


def test_time_away_is_no_savings_book():
    line = line_of(One("old", "o0"), One("old", "o1"))
    line.take()
    line.charge("old", 1_000)
    line.come("new")
    line.put(One("new", "n0"))
    line.charge("new", 10)  # it begins where the others are, not a thousand behind
    assert take_all(line, cost=lambda item: 0) == ["o1", "n0"]


def test_an_account_goes_with_the_last_request():
    line = line_of(One("mia"), One("mia"))
    line.go("mia")
    assert "mia" in line._accounts
    line.go("mia")
    line.charge("mia", 5)  # too late, and no error
    assert not line._accounts and not line._away


def test_somebody_new_begins_at_the_lowest_account_and_not_at_the_highest():
    line = line_of(One("a"), One("b"), One("c"))
    for name, tokens in (("a", 900), ("b", 300), ("c", 600)):
        line.charge(name, tokens)
    line.come("new")
    assert line._accounts["new"].spent == 300


def test_whoever_comes_back_finds_the_account_again_if_it_is_above_the_lowest():
    line = line_of(One("a"), One("b"), One("c"))
    line.charge("a", 500)
    line.charge("b", 100)
    line.go("a")
    line.go("b")
    line.charge("c", 200)
    line.come("a")
    line.come("b")
    assert (line._accounts["a"].spent, line._accounts["b"].spent) == (500, 200) and not line._away


def test_who_has_nothing_above_the_lowest_leaves_nothing_behind_and_with_the_last_one_all_is_forgotten():
    line = line_of(One("a"), One("b"))
    line.go("a")
    assert not line._away  # it has as little as the other one
    line.come("a")
    line.charge("a", 5)
    line.go("a")
    assert line._away == {"a": 5}
    line.go("b")
    assert not line._away


def test_the_accounts_of_those_who_have_left_are_bounded():
    line = line_of(One("stays"))
    for n in range(3 * AWAY):
        line.come(f"c-{n}")
        line.charge(f"c-{n}", 10)
        line.go(f"c-{n}")
        assert len(line._away) <= AWAY
    assert f"c-{3 * AWAY - 1}" in line._away and "c-0" not in line._away
    line.charge("stays", 50)  # now none of them says anything any more
    for n in range(AWAY):
        line.come(f"d-{n}")
        line.go(f"d-{n}")
    line.come("e")
    line.charge("e", 1)
    line._tidy_at = 0
    line.go("e")
    assert list(line._away) == ["e"]


def test_every_tenth_place_goes_to_a_job_if_one_waits():
    items = [One("mia", f"c{n}") for n in range(25)] + [One("night", f"j{n}", "job") for n in range(4)]
    order = take_all(line_of(*items))
    assert [order.index(f"j{n}") for n in range(4)] == [9, 19, 27, 28]
    assert take_all(line_of(*items[::-1], chat_first=False, fair=False))[:4] == ["j3", "j2", "j1", "j0"]


def test_chats_without_jobs_behind_them_save_up_no_turn_for_a_job():
    line = line_of(*[One("mia", f"c{n}") for n in range(15)])
    for _ in range(12):
        line.take()
    line.come("night")
    line.put(One("night", "j", "job"))
    assert line.take().kind == "chat"


@pytest.mark.parametrize("fair", [True, False])
def test_who_has_no_place_now_does_not_block_the_others(fair):
    line = line_of(One("a", "book"), One("a", "after the book"), One("b", "note"), fair=fair, chat_first=True)
    small = take_all(line, can=lambda item: item.name != "book")
    assert small == (["note"] if fair else [])  # in one single line everybody stands behind the book
    assert len(line) == (2 if fair else 3) and take_all(line)[0] == "book"


def test_a_job_may_go_if_no_chat_can():
    line = line_of(One("a", "chat"), One("b", "job", "job"))
    assert line.take(lambda item: item.kind == "job").name == "job"
    assert line.waiting == {"chat": 1, "job": 0}


def test_out_of_the_line():
    first, second = One("mia", "first"), One("mia", "second")
    line = line_of(first, second)
    line.remove(first)
    assert line.take() is second and len(line) == 0 and line.take() is None


# -- the breaker -----------------------------------------------------------------------------------------------------
def test_it_opens_after_failures_in_a_row_and_lets_one_look():
    breaker = Breaker(3, 10.0)
    for ok in (False, False, True, False, False):
        breaker.result(breaker.enter(), ok, 0.0)
    assert breaker.state(0.0) == "closed"
    breaker.result(breaker.enter(), False, 1.0)
    assert breaker.state(10.9) == "open" and not breaker.ready(10.9) and breaker.opened == 1
    assert breaker.ready(11.0) and breaker.state(11.0) == "half_open"
    ticket = breaker.enter()
    assert not breaker.ready(11.0)
    breaker.result(ticket, False, 12.0)
    assert breaker.state(21.9) == "open" and breaker.opened == 2
    breaker.result(breaker.enter(), True, 23.0)
    assert breaker.state(23.0) == "closed" and breaker.ready(23.0)


def test_an_end_that_says_nothing_about_the_server_changes_nothing():
    breaker = Breaker(1, 10.0)
    breaker.result(breaker.enter(), None, 0.0)
    assert breaker.state(0.0) == "closed"
    breaker.result(breaker.enter(), False, 0.0)
    breaker.result(breaker.enter(), None, 10.0)  # the one who should look has left
    assert breaker.ready(10.0) and breaker.state(10.0) == "half_open"  # that proves nothing, so the next one looks


def test_a_customer_who_leaves_does_not_make_up_for_failures():
    breaker = Breaker(3, 10.0)
    for ok in (False, False, None, False):
        breaker.result(breaker.enter(), ok, 0.0)
    assert breaker.state(0.0) == "open"


def test_the_first_word_of_the_one_who_looks_is_enough():
    breaker = Breaker(1, 10.0)
    old = breaker.enter()
    breaker.result(breaker.enter(), False, 0.0)
    looks = breaker.enter()
    breaker.heard(old, 10.0)  # a word of an answer from before
    assert breaker.state(10.0) == "half_open"
    breaker.heard(looks, 11.0)
    assert breaker.state(11.0) == "closed" and breaker.ready(11.0)
    breaker.result(looks, False, 50.0)  # what becomes of it later is a matter of its own
    assert breaker.state(50.0) == "closed"
    closed = Breaker(2, 10.0)
    closed.result(closed.enter(), False, 0.0)
    closed.heard(closed.enter(), 0.0)  # with a closed breaker a first word makes up for nothing
    closed.result(closed.enter(), False, 0.0)
    assert closed.state(0.0) == "open"


def test_an_answer_from_before_does_not_close_it():
    breaker = Breaker(1, 10.0)
    old, bad = breaker.enter(), breaker.enter()
    breaker.result(bad, False, 0.0)
    breaker.enter()
    breaker.result(old, True, 10.5)
    assert breaker.state(10.5) == "half_open" and not breaker.ready(10.5)
