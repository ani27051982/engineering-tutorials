"""Unit: limits in requests, tokens and places; the gateway that takes and gives back; the usage log.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from serving.gateway import Gateway
from serving.limits import Bucket, Grant, Limiter, Refusal
from serving.loop import Loop
from serving.settings import Limits, Settings
from serving.usage import Line, UsageLog, UsageStore
from tests.helpers import STILL, Heard, Scripted, ask, drawn, system, text

pytestmark = pytest.mark.unit

FREE = Limits(tokens=None, running=None)


# -- limits ----------------------------------------------------------------------------------------------------------
def test_a_bucket_fills_with_time_and_holds_one_minute():
    bucket = Bucket(600, 0.0)
    bucket.take(600, 0.0)
    assert bucket.level(1.0) == 10 and bucket.wait(20, 1.0) == 1.0 and bucket.wait(5, 1.0) == 0
    assert bucket.level(500.0) == 600
    bucket.take(-50, 500.0)
    assert bucket.level(500.0) == 600  # what is given back to a full bucket runs over


def test_the_largest_answer_is_taken_at_the_door_and_the_rest_comes_back():
    limiter = Limiter(Limits(tokens=6_000))
    grant = limiter.admit("mia", 1_000, 2_000, 0.0)
    assert (
        isinstance(grant, Grant)
        and grant.taken == 3_000
        and limiter.look("mia", 0.0) == {"tokens_a_minute": 6_000, "tokens_left": 3_000, "running": 1}
    )
    limiter.settle(grant, 1_250, 0.0)
    limiter.settle(grant, 9_999, 0.0)  # twice is once
    assert limiter.look("mia", 0.0) == {"tokens_a_minute": 6_000, "tokens_left": 4_750, "running": 0}


def test_a_guess_that_was_too_low_is_paid_afterwards():
    limiter = Limiter(Limits(tokens=6_000, charge="guess", guess=200))
    grant = limiter.admit("mia", 5_000, 2_000, 0.0)
    assert grant.taken == 5_200 and limiter.admit("mia", 10, 100, 0.0).taken == 110  # the guess is never above the largest answer
    limiter.settle(grant, 7_000, 0.0)
    assert limiter.look("mia", 0.0)["tokens_left"] == 6_000 - 7_000 - 110
    refusal = limiter.admit("mia", 10, 100, 0.0)
    assert refusal == Refusal("token_limit", pytest.approx((110 + 1_110) / 100))


def test_counting_afterwards_lets_everybody_in_who_comes_at_the_same_moment():
    limiter = Limiter(Limits(tokens=1_000, charge="after", running=None))
    grants = [limiter.admit("mia", 5_000, 2_000, 0.0) for _ in range(10)]
    assert all(isinstance(g, Grant) and g.taken == 0 for g in grants)
    limiter.settle(grants[0], 5_000, 0.0)
    assert limiter.admit("mia", 1, 1, 0.0).reason == "token_limit"


def test_every_limit_says_its_name_and_takes_nothing_if_another_one_refuses():
    limiter = Limiter(Limits(requests=2, tokens=1_000, running=3))
    assert limiter.admit("mia", 900, 200, 0.0) == Refusal("larger_than_limit", None)
    assert limiter.admit("mia", 100, 100, 0.0).taken == 200
    assert limiter.admit("mia", 800, 100, 0.0).reason == "token_limit"
    assert limiter.admit("mia", 100, 100, 0.0).taken == 200
    assert limiter.admit("mia", 100, 100, 0.0) == Refusal("request_limit", 30.0)
    assert limiter.look("mia", 0.0)["tokens_left"] == 600
    assert limiter.admit("mia", 100, 100, 30.0).taken == 200
    assert limiter.admit("mia", 1, 1, 90.0) == Refusal("running_limit", 1.0)
    assert limiter.admit("noor", 100, 100, 0.0).taken == 200


def test_new_limits_for_one_customer_count_what_is_running_and_give_no_full_bucket():
    limiter = Limiter(Limits(tokens=1_000, running=5))
    first = limiter.admit("mia", 500, 400, 0.0)
    limiter.set("mia", Limits(tokens=2_000, running=1), 0.0)
    assert limiter.look("mia", 0.0) == {"tokens_a_minute": 2_000, "tokens_left": 100, "running": 1}
    assert limiter.admit("mia", 1, 1, 0.0).reason == "running_limit"
    limiter.settle(first, 500, 0.0)
    assert limiter.look("mia", 0.0) == {"tokens_a_minute": 2_000, "tokens_left": 500, "running": 0}
    limiter.set("noor", FREE, 0.0)
    assert limiter.look("noor", 0.0)["tokens_left"] is None and limiter.limits.tokens == 1_000


def test_a_change_of_one_limit_leaves_the_others_as_empty_as_they_were():
    limiter = Limiter(Limits(requests=2, tokens=1_000, running=5))
    for _ in range(2):
        limiter.settle(limiter.admit("mia", 100, 100, 0.0), 200, 0.0)
    limiter.set("mia", Limits(requests=2, tokens=1_000, running=9), 0.0)
    assert limiter.admit("mia", 1, 1, 0.0) == Refusal("request_limit", 30.0) and limiter.look("mia", 0.0)["tokens_left"] == 600


def test_a_limit_that_is_new_counts_what_is_running_at_its_end():
    limiter = Limiter(FREE)
    grant = limiter.admit("mia", 500, 5_000, 0.0)
    assert grant.taken == 0  # nothing was there to take it from
    limiter.set("mia", Limits(tokens=1_000), 0.0)
    limiter.settle(grant, 1_500, 0.0)
    assert limiter.look("mia", 0.0)["tokens_left"] == -500


def test_a_limit_of_nothing_is_a_limit():
    for limits, reason in (
        (Limits(tokens=0), "larger_than_limit"),
        (Limits(tokens=0, charge="after"), "token_limit"),
        (Limits(tokens=None, requests=0), "request_limit"),
        (Limits(tokens=None, running=0), "running_limit"),
    ):
        assert Limiter(limits).admit("mia", 1, 1, 0.0) == Refusal(reason, None)
        _, way, gateway = scripted(limits=limits)
        heard = Heard()
        gateway.open("mia", drawn(), heard)
        assert heard.end.finish == reason and not way.sent and gateway.wait("mia", drawn(), reason) is None  # it never gets better
    assert Bucket(0, 0.0).wait(0, 0.0) == 0


def test_customers_who_are_done_leave_nothing_behind():
    limiter = Limiter(Limits(tokens=600, running=5))
    limiter.admit("runs", 1, 1, 0.0)
    for n in range(3_000):
        limiter.settle(limiter.admit(f"c-{n}", 10, 10, float(n)), 20, float(n))
    assert len(limiter._accounts) <= 1_000 and limiter.look("runs", 3_000.0)["running"] == 1


# -- the gateway -----------------------------------------------------------------------------------------------------
def scripted(**changes):
    loop = Loop()
    way = Scripted()
    return loop, way, Gateway(loop, replace(Settings(), **changes), way, UsageLog(UsageStore()))


def test_every_end_has_a_status():
    loop, way, gateway = scripted()
    for finish in Gateway.STATUS:
        heard = Heard(loop)
        gateway.open("mia", drawn(), heard)
        way.end(-1, finish)
        assert heard.end.finish == finish
    assert gateway.inside == 0 and sum(gateway.count[f] for f in Gateway.STATUS) == gateway.count["asked"] == len(Gateway.STATUS)
    assert gateway.limiter.look("mia", 0.0)["running"] == 0


def test_too_long_for_any_server():
    _, way, gateway = scripted()
    heard = Heard()
    gateway.open("mia", drawn(59_000, largest=1_001), heard)
    assert heard.end.finish == "too_long" and not way.sent
    assert gateway.log.store.last(1)[0]["used"] == 0


def test_the_limit_gets_back_what_was_not_used_whatever_the_end_is():
    for finish, written, used in (
        ("stop", 40, 140),
        ("busy", 0, 0),
        ("full", 0, 0),
        ("interrupted", 7, 107),
        ("interrupted", 0, 0),
        ("lost", 7, 107),
        ("lost", 0, 0),
        ("too_late", 0, 0),
    ):
        _, way, gateway = scripted()
        gateway.open("mia", drawn(100, largest=500), Heard())
        assert gateway.limiter.look("mia", 0.0)["tokens_left"] == 200_000 - 600
        way.end(finish=finish, written=written)
        assert gateway.limiter.look("mia", 0.0)["tokens_left"] == 200_000 - used
        line = gateway.log.store.last(1)[0]
        assert (line["finish"], line["taken"], line["used"], line["written"]) == (finish, 600, used, written)


def test_a_chat_ends_at_its_deadline_and_a_job_does_not():
    loop, way, gateway = scripted(deadline=60.0)
    chat, job = Heard(loop), Heard(loop)
    gateway.open("mia", drawn(own="chat"), chat)
    gateway.open("mia", drawn(kind="job"), job)
    way.word(0, 3)
    loop.run_until(100.0)
    assert (chat.end.finish, chat.end.written, chat.ended_at) == ("too_late", 3, 60.0) and way.hung_up == ["r-000001"] and not job.ends
    way.word(0, 4)
    way.end(0)
    assert chat.numbers == [3] and chat.end.finish == "too_late" and gateway.count["too_late"] == 1


def test_hanging_up_pays_for_what_was_written():
    loop, way, gateway = scripted()
    heard = Heard(loop)
    hang_up = gateway.open("mia", drawn(100, largest=500), heard)
    way.word(0, 25)
    hang_up()
    hang_up()
    assert heard.ends == [] and way.hung_up == ["r-000001"] and gateway.count["closed"] == 1 and gateway.inside == 0
    assert gateway.limiter.look("mia", 0.0) == {"tokens_a_minute": 200_000, "tokens_left": 200_000 - 125, "running": 0}
    assert gateway.kept == gateway.missed == 0


def test_whoever_leaves_or_is_too_late_finds_in_the_log_what_the_router_knew():
    for finish in ("closed", "too_late"):
        s = system(servers=1, deadline=2.0)
        ask(s, drawn(1_000, 5, "talk"))
        s.loop.run_until(1.0)
        heard = ask(s, drawn(1_500, 1_000, "talk", largest=1_000))
        s.loop.run_until(2.0)
        if finish == "closed":
            heard.hang_up()
        s.loop.run_until(10.0)
        line = s.usage.store.last(1)[0]
        assert (line["finish"], line["model"], line["cached"], line["read"], line["moves"]) == (finish, "large-1", 1_000, 500, 0)
        assert s.gateway.tokens["cached"] == 1_000 and s.gateway.inside == 0


def test_a_router_that_cannot_be_reached_leaves_nothing_behind():
    _, way, gateway = scripted()

    def broken(work, listener):
        raise RuntimeError("no more threads")

    way.send = broken
    with pytest.raises(RuntimeError):
        gateway.open("mia", drawn(kind="job"), Heard())
    assert gateway.inside == 0 and gateway.limiter.look("mia", 0.0) == {"tokens_a_minute": 200_000, "tokens_left": 200_000, "running": 0}
    assert gateway.log.store.last(1)[0]["finish"] == "lost"


def test_a_hang_up_that_fails_ends_the_request_all_the_same():
    _, way, gateway = scripted()
    way.send = lambda work, listener: lambda: 1 / 0
    hang_up = gateway.open("mia", drawn(), Heard())
    with pytest.raises(ZeroDivisionError):
        hang_up()
    assert gateway.inside == 0 and gateway.count["closed"] == 1 and gateway.limiter.look("mia", 0.0)["running"] == 0


def test_cached_tokens_are_counted_and_not_those_that_were_read():
    _, way, gateway = scripted()
    gateway.open("mia", drawn(100), Heard())
    way.end(written=7, cached=40, read=60)
    assert dict(gateway.tokens) == {"prompt": 100, "cached": 40, "written": 7}


def test_when_to_ask_again():
    _, way, gateway = scripted(limits=Limits(tokens=6_000, running=1))
    big = drawn(4_000, largest=1_000)
    gateway.open("mia", big, Heard())
    assert gateway.wait("mia", big, "too_long") is None and gateway.wait("mia", big, "larger_than_limit") is None
    assert gateway.wait("mia", big, "running_limit") == 1
    way.end(written=1_000)
    assert gateway.wait("mia", big, "token_limit") == 40  # 1,000 are left, 4,000 are missing, 100 come in a second
    assert gateway.wait("noor", big, "busy") == 2 and gateway.wait("noor", big, "too_late") is None
    assert gateway.wait("mia", drawn(1_050, largest=10), "token_limit") == 1


def test_promises_that_were_kept_and_the_histogram():
    loop, way, gateway = scripted()
    for wait, words, last in ((1.0, 11, 1.0), (2.5, 11, 1.0), (1.0, 11, 1.01), (1.0, 1, 0.0), (40.0, 5, 0.1)):
        way.sent.clear()
        gateway.open("mia", drawn(), Heard(loop))
        loop.run_until(loop.now + wait)
        way.word()
        loop.run_until(loop.now + last)
        way.end(written=words)
    assert (gateway.kept, gateway.missed) == (2, 3)
    assert gateway.first == [0, 0, 0, 3, 0, 1, 0, 0, 1] and gateway.first_sum == pytest.approx(45.5)
    gateway.open("mia", drawn(kind="job"), Heard(loop))
    way.word(-1)
    way.end(-1)
    assert sum(gateway.first) == 5 and gateway.kept == 2
    assert gateway.first_words(loop.now - 41) == [1.0, 40.0]


def test_the_pace_of_a_text_is_judged_by_its_words_and_not_by_the_end():
    loop, way, gateway = scripted()
    gateway.open("mia", text("write 2 words"), Heard(loop))
    way.word(0, 1, ("a",))
    loop.run_until(0.1)
    way.word(0, 2, ("b",))
    loop.run_until(5.0)
    way.end(written=2)
    assert gateway.kept == 1


def test_the_whole_way_for_one_customer():
    s = system()
    heard = ask(s, text("hello there write 5 words"))
    s.loop.run_until(5)
    assert (
        len(heard.said) == 5
        and heard.end.server == "large-1-1"
        and s.usage.store.sums("mia") == {"requests": 1, "used": 10, "cached": 0, "written": 5}
    )
    assert STILL.servers == 2 == len(s.router.entries)


# -- the usage log -----------------------------------------------------------------------------------------------------
def line(n, customer="mia", **changes):
    return replace(Line(f"r-{n}", 0.0, customer, "chat", "large-1", "stop", 10, 5, 2, 8, 0, 15, 15, 0, 0.1, 0.2), **changes)


def test_the_log_goes_on_without_its_store_and_catches_up():
    store = UsageStore(lines=5)
    log = UsageLog(store, most=3)
    store.up = False
    for n in range(5):
        log.write(line(n))
    assert len(log.waiting) == 3 and log.lost == 2 and not store.lines
    store.up = True
    log.write(line(5))  # one more is too many again: the oldest is lost before the others are sent
    assert [x.id for x in store.lines] == ["r-3", "r-4", "r-5"] and log.lost == 3 and not log.waiting


def test_a_store_that_is_away_says_so_and_not_zero():
    store = UsageStore()
    store.write(line(1))
    store.up = False
    for ask_it in (lambda: store.sums("mia"), lambda: store.last(1)):
        with pytest.raises(ConnectionError):
            ask_it()


def test_the_store_keeps_the_last_lines_and_forgets_old_customers():
    store = UsageStore(lines=4, customers=2)
    for n, customer in enumerate(("mia", "noor", "mia", "zoe")):
        store.write(line(n, customer))
    assert store.sums("mia") == {"requests": 2, "used": 30, "cached": 4, "written": 10}
    assert store.sums("noor") == {"requests": 0, "used": 0, "cached": 0, "written": 0}
    assert [x["id"] for x in store.last(2)] == ["r-3", "r-2"] and "prompt" in store.last(1)[0]


def test_no_line_of_the_log_holds_a_word_of_the_prompt():
    s = system()
    ask(s, text("a very secret question write 5 words"))
    s.loop.run_until(5)
    assert "secret" not in repr(s.usage.store.lines)
