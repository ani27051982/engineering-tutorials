"""Unit: time, events, and messages that are on their way.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from serving.loop import Loop, RealTime

pytestmark = pytest.mark.unit


def test_events_run_in_order_of_time_and_then_of_their_making():
    loop, seen = Loop(), []
    loop.at(2.0, seen.append, "late")
    loop.at(1.0, seen.append, "first")
    loop.after(1.0, seen.append, "second")
    loop.cancel(loop.at(1.5, seen.append, "never"))
    loop.cancel(None)
    loop.run_until(1.7)
    assert seen == ["first", "second"] and loop.now == 1.7 and loop.next_time() == 2.0
    loop.run_until(3.0)
    assert seen[-1] == "late" and loop.next_time() is None


def test_an_event_for_the_past_runs_now_and_time_does_not_go_back():
    loop, seen = Loop(), []
    loop.run_until(5.0)
    loop.at(1.0, lambda: seen.append(loop.now))
    loop.run_until(5.0)
    assert seen == [5.0]


def test_the_clock_waits_for_every_word_that_is_on_its_way():
    loop = Loop()
    loop.sent("a-1")
    with pytest.raises(TimeoutError, match="a-1"):
        loop.settle(0.01)
    loop.arrived("a-1")
    loop.settle(0.01)
    loop.answered("a-1")
    loop.answered("a-1")
    loop.received("a-1")
    with pytest.raises(TimeoutError):
        loop.settle(0.01)
    assert loop.finished("a-1") and not loop.finished("a-1")
    loop.settle(0.01)


def test_nobody_waits_for_an_answer_to_somebody_who_has_left():
    loop = Loop()
    loop.answered("ghost")
    loop.arrived("ghost")
    loop.received("ghost")
    loop.left("ghost")
    loop.settle(0.01)


def test_the_clock_waits_until_the_server_has_noticed_that_the_caller_has_left():
    loop = Loop()
    loop.sent("a-1")
    loop.arrived("a-1")
    loop.left("a-1")
    # The bug: the thread that was reading finds the connection closed and says that its call is over. For the clock it is
    # not, before the other side knows.
    assert not loop.finished("a-1")
    with pytest.raises(TimeoutError):
        loop.settle(0.01)
    loop.over("a-1")
    loop.settle(0.01)
    # A caller who leaves before anybody has the request, or after everything is over, holds nobody up.
    loop.sent("a-2")
    loop.left("a-2")
    loop.sent("a-3")
    loop.arrived("a-3")
    loop.over("a-3")
    loop.left("a-3")
    loop.settle(0.01)


def test_advance_lets_the_messages_of_one_moment_arrive_before_the_next():
    loop, seen = Loop(), []

    def message():
        loop.sent("m")
        threading.Thread(target=read).start()

    def read():
        with loop.lock:
            seen.append(loop.now)
            loop.after(0.5, seen.append, "after it")
            loop.finished("m")

    loop.after(1.0, message)
    loop.after(1.2, seen.append, "later")
    loop.advance(2.0)
    assert seen == [1.0, "later", "after it"] and loop.now == 2.0


def test_advance_looks_again_if_somebody_comes_between_the_look_and_the_lock(monkeypatch):
    loop, rounds = Loop(), []

    def settle(limit=30.0):
        rounds.append(1)
        if len(rounds) == 1:
            loop.sent("late")  # it has just come
        else:
            loop.finished("late")

    monkeypatch.setattr(loop, "settle", settle)
    loop.advance(1.0)
    assert len(rounds) == 2 and loop.now == 1.0


def test_the_real_clock_goes_on_after_an_event_that_fails(caplog):
    loop, done = Loop(), threading.Event()

    def broken():
        raise RuntimeError("a mistake")

    loop.at(0.0, broken)
    loop.at(0.001, done.set)
    clock = RealTime(loop, tick=0.001)
    clock.start()
    assert done.wait(30)
    clock.stop()
    assert "a mistake" in caplog.text
