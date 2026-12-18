"""Integration: the last-room strategies on the real sqlite3 store, with real threads.

A barrier makes every thread read before any thread writes, so the race
that loses an update happens on every run (no timing luck needed).

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from tests.helpers import store_with_hotel

pytestmark = pytest.mark.integration

N = 8
NIGHT = "2027-04-30"


def race(worker):
    store = store_with_hotel(rooms=10)
    store.raw_increment("lis-007", "std", NIGHT, 9)  # one room left
    barrier = threading.Barrier(N)
    results = []
    lock = threading.Lock()

    def run():
        ok = worker(store, barrier)
        with lock:
            results.append(ok)
    threads = [threading.Thread(target=run) for _ in range(N)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    return sum(results), store.read_night("lis-007", "std", NIGHT)["total_reserved"]


def blind(store, barrier):
    row = store.read_night("lis-007", "std", NIGHT)
    barrier.wait()
    if row["total_reserved"] < row["total_inventory"]:
        store.write_reserved_blind("lis-007", "std", NIGHT, row["total_reserved"] + 1)
        return True
    return False


def optimistic(store, barrier):
    first = True
    while True:
        row = store.read_night("lis-007", "std", NIGHT)
        if first:
            barrier.wait()
            first = False
        if row["total_reserved"] >= row["total_inventory"]:
            return False
        if store.write_reserved_if_version("lis-007", "std", NIGHT, row["total_reserved"] + 1, row["version"]):
            return True


def conditional(store, barrier):
    barrier.wait()
    return store.increment_if_available("lis-007", "std", NIGHT)


def pessimistic(store, barrier):
    barrier.wait()
    return store.reserve_pessimistic("lis-007", "std", NIGHT)


def test_read_then_blind_write_tells_every_thread_it_booked_the_last_room():
    booked, counter = race(blind)
    assert booked == N and counter == 10  # 8 guests confirmed, the counter moved by one: 7 lost updates


@pytest.mark.parametrize("worker", [optimistic, conditional, pessimistic], ids=lambda w: w.__name__)
def test_safe_strategies_sell_the_last_room_exactly_once(worker):
    assert race(worker) == (1, 10)
