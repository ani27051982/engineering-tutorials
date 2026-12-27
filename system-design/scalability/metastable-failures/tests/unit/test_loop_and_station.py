"""Unit: the loop of events, and the station where work waits.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from metastable.loop import Loop, RealTime
from metastable.station import Job, Rules, Station

pytestmark = pytest.mark.unit


def test_events_run_in_order_and_ties_in_the_order_they_came():
    loop, seen = Loop(), []
    loop.at(2.0, seen.append, "b")
    loop.at(1.0, seen.append, "a")
    loop.after(2.0, seen.append, "c")
    loop.run_until(1.5)
    assert seen == ["a"] and loop.now == 1.5
    loop.run_until(9.0)
    assert seen == ["a", "b", "c"] and loop.now == 9.0


def test_a_cancelled_event_does_nothing_and_is_not_the_next_one():
    loop, seen = Loop(), []
    loop.cancel(loop.at(1.0, seen.append, "x"))
    loop.at(3.0, seen.append, "y")
    assert loop.next_time() == 3.0
    loop.cancel(loop.at(2.0, seen.append, "z"))
    loop.run_until(4.0)
    assert seen == ["y"] and loop.next_time() is None


def test_an_event_may_plan_another_one_for_the_same_moment():
    loop, seen = Loop(), []
    loop.at(1.0, lambda: loop.after(0.0, seen.append, loop.now))
    loop.run_until(1.0)
    assert seen == [1.0]


def test_settle_waits_for_a_message_and_gives_up_on_one_that_is_lost():
    loop = Loop()
    loop.sent("a")
    with pytest.raises(TimeoutError, match="'a', 'request'"):
        loop.settle(limit=0.01)
    arrival = threading.Timer(0.01, loop.arrived, ["a"])
    arrival.start()
    loop.settle()
    loop.answered("a")
    with pytest.raises(TimeoutError, match="answer"):
        loop.settle(limit=0.01)
    assert loop.finished("a") and not loop.finished("a")
    loop.answered("a")  # nobody waits for it any more
    loop.settle(limit=0.01)
    arrival.join()


def test_advance_stops_at_each_moment_that_has_events():
    loop, seen = Loop(), []
    for at in (0.5, 1.0, 1.0, 5.0):
        loop.at(at, lambda: seen.append(loop.now))
    loop.advance(2.0)
    assert seen == [0.5, 1.0, 1.0] and loop.now == 2.0


def test_real_time_moves_the_loop_until_it_is_stopped():
    loop, came = Loop(), threading.Event()
    clock = RealTime(loop, tick=0.001)
    with loop.lock:
        loop.at(0.01, came.set)
    clock.start()
    assert came.wait(30)
    clock.stop()
    stopped = loop.now
    assert stopped >= 0.01 and loop.now == stopped


# ---------------------------------------------------------------------------------------------------------
class Bench:
    """A station and what became of the jobs, by name."""

    def __init__(self, workers=1, **rules):
        self.loop = Loop()
        self.station = Station(self.loop, "bench", workers, Rules(**rules))
        self.done, self.dropped = [], []

    def job(self, name, cost=1.0, **more):
        return self.station.submit(Job(cost, lambda job: self.done.append((name, self.loop.now)),
                                       lambda job: self.dropped.append((name, self.loop.now)), **more))


def test_one_worker_does_one_job_at_a_time_first_come_first_served():
    b = Bench()
    assert all([b.job("a"), b.job("b"), b.job("c")])
    assert len(b.station.waiting) == 2
    b.loop.run_until(1.5)
    assert len(b.station.waiting) == 1
    b.loop.run_until(9)
    assert b.done == [("a", 1.0), ("b", 2.0), ("c", 3.0)] and not b.station.waiting
    assert (b.station.stats.busy, b.station.stats.done, b.station.stats.peak_running) == (3.0, 3, 1)


def test_newest_first_takes_the_last_one_and_drops_the_oldest_when_full():
    b = Bench(cap=2, newest_first=True)
    for name in "abcd":
        assert b.job(name)
    b.loop.run_until(9)
    assert [n for n, _ in b.done] == ["a", "d", "c"] and b.dropped == [("b", 0.0)]


def test_newest_first_without_any_line_refuses():
    b = Bench(cap=0, newest_first=True)
    assert [b.job("a"), b.job("b")] == [True, False]
    b.loop.run_until(9)
    assert b.done == [("a", 1.0)] and not b.dropped


def test_a_full_line_refuses_and_calls_nobody():
    b = Bench(cap=1)
    assert [b.job("a"), b.job("b"), b.job("c")] == [True, True, False]
    b.loop.run_until(9)
    assert [n for n, _ in b.done] == ["a", "b"] and not b.dropped


def test_work_that_would_end_too_late_is_dropped_without_being_done():
    b = Bench(drop_expired=True)
    b.job("a")
    b.job("just in time", deadline=2.0)
    b.job("would end late", deadline=2.9)
    b.job("no deadline")
    b.loop.run_until(9)
    assert b.done == [("a", 1.0), ("just in time", 2.0), ("no deadline", 3.0)] and b.dropped == [("would end late", 2.0)]
    assert b.station.stats.busy == 3.0


def test_without_the_rule_late_work_is_done_all_the_same():
    b = Bench()
    b.job("a")
    b.job("late", deadline=0.5)
    b.loop.run_until(9)
    assert b.done[-1] == ("late", 2.0)


def test_a_long_line_makes_work_slower_but_not_without_end():
    b = Bench(slow_from=2, slowest=1.75)
    for name in "abcde":
        b.job(name)
    b.loop.run_until(99)
    # a began alone; then 3, 2, 1 and 0 were waiting: 1.75 (not 2.5), 1.75 (not 2), 1.5, 1.
    assert [at for _, at in b.done] == [1.0, 2.75, 4.5, 6.0, 7.0]


def test_deadlines_are_judged_by_what_a_long_line_makes_of_the_work():
    """With three behind it, "b" would take 2 s and not 1. It must not be begun only to end too late."""
    b = Bench(drop_expired=True, slow_from=2, slowest=2.0)
    b.job("a")
    b.job("b", deadline=2.5)
    for name in "cde":
        b.job(name, deadline=99.0)
    b.loop.run_until(99)
    assert b.dropped == [("b", 1.0)] and [n for n, _ in b.done] == ["a", "c", "d", "e"]


@pytest.mark.parametrize("workers, share, away", [(4, 1.0, 4), (4, 0.25, 1), (5, 0.5, 3), (2, 0.25, 1), (1, 0.5, 1), (10, 0.3, 3), (4, 0.0, 0)])
def test_a_fault_takes_whole_workers_and_at_least_one(workers, share, away):
    b = Bench(workers=workers)
    b.station.take_workers(share)
    assert b.station.away == away


def test_workers_that_are_away_start_nothing_and_begin_again_when_they_are_back():
    b = Bench(workers=4)
    b.job("running")
    b.station.take_workers(1.0)
    b.job("waits")
    b.loop.run_until(5)
    assert b.done == [("running", 1.0)]
    b.station.take_workers(0.5)
    assert b.station.away == 2
    b.loop.run_until(9)
    assert b.done[-1] == ("waits", 6.0)


def test_a_slow_station_takes_longer_and_judges_deadlines_by_that():
    b = Bench(drop_expired=True)
    b.station.slow = 3.0
    b.job("a")
    b.job("late when slow", deadline=5.0)
    b.loop.run_until(9)
    assert b.done == [("a", 3.0)] and b.dropped == [("late when slow", 3.0)]


def test_empty_throws_away_what_waits_and_kill_also_what_runs():
    b = Bench()
    for name in "abc":
        b.job(name)
    assert b.station.empty() == 2
    b.job("d")
    b.station.kill()
    b.loop.run_until(9)
    assert not b.done and [n for n, _ in b.dropped] == ["b", "c", "a", "d"]
    assert b.job("e")
    b.loop.run_until(20)
    assert b.done == [("e", 10.0)]


def test_begins_is_called_when_a_worker_takes_the_job():
    b, began = Bench(), []
    b.job("a")
    b.job("b", begins=lambda: began.append(b.loop.now))
    b.loop.run_until(0.5)
    assert began == []
    b.loop.run_until(9)
    assert began == [1.0]
