"""Unit tests for TransferService: claim, phases, replay, conflicts, crashes, leases, TTL.

Author: Animesh Kumar Dubey
"""

import threading
import time

import pytest

from idempotency import Crash, ExternalRail, FakeClock, TransferService
from idempotency.model import COMPLETED, FAILED, FINISHED, IN_PROGRESS, RAIL_SENT, STARTED, TRANSFER_CREATED
from idempotency.service import DAY_MS, LeaseLost

pytestmark = pytest.mark.unit

BODY = {"from_account": "acc-1", "to": "ext-1", "amount": 1_000, "currency": "USD"}


@pytest.fixture
def world():
    clock = FakeClock(1_000_000)
    svc = TransferService(clock=clock, lease_ms=5_000)
    svc.put_account("acme", "acc-1", 10_000)
    return svc, clock


def crash_once(point):
    fired = []

    def fault(p):
        if p == point and not fired:
            fired.append(p)
            raise Crash(p)

    return fault


def test_first_request_moves_money_once_and_stores_the_response(world):
    svc, _ = world
    r = svc.submit("acme", "k1", BODY)
    assert r.status == 201 and not r.replayed
    assert r.json()["status"] == "succeeded" and r.json()["amount"] == 1_000
    rec = svc.get_key("acme", "k1")
    assert rec.status == COMPLETED and rec.recovery_point == FINISHED and rec.response.body == r.body
    assert svc.get_account("acme", "acc-1").balance == 9_000 and len(svc.rail.movements) == 1


def test_retry_replays_the_same_bytes_without_running_again(world):
    svc, _ = world
    first = svc.submit("acme", "k1", BODY)
    again = svc.submit("acme", "k1", BODY)
    assert again.replayed and again.status == 201 and again.body == first.body
    assert ("Idempotent-Replayed", "true") in again.headers
    assert len(svc.rail.movements) == 1 and svc.rail.calls == 1


def test_same_key_with_a_different_body_is_422_and_nothing_runs(world):
    svc, _ = world
    svc.submit("acme", "k1", BODY)
    r = svc.submit("acme", "k1", {**BODY, "to": "ext-2"})
    assert r.status == 422 and r.json()["error"] == "idempotency_key_reused"
    assert len(svc.rail.movements) == 1 and svc.get_account("acme", "acc-1").balance == 9_000


def test_keys_are_scoped_per_client(world):
    svc, _ = world
    svc.put_account("globex", "acc-1", 5_000)
    a = svc.submit("acme", "same", BODY)
    b = svc.submit("globex", "same", BODY)
    assert a.status == b.status == 201 and not b.replayed and a.json()["id"] != b.json()["id"]


@pytest.mark.parametrize("body, status, error", [
    ({**BODY, "amount": 50_000}, 402, "insufficient_funds"),
    ({**BODY, "from_account": "nope"}, 404, "account_not_found"),
    ({**BODY, "currency": "EUR"}, 400, "currency_mismatch"),
])
def test_definitive_failures_are_stored_and_replayed(world, body, status, error):
    svc, _ = world
    first = svc.submit("acme", "k1", body)
    again = svc.submit("acme", "k1", body)
    assert first.status == again.status == status and first.json()["error"] == error
    assert again.replayed and svc.get_key("acme", "k1").status == FAILED
    assert svc.get_account("acme", "acc-1").balance == 10_000


def test_rail_decline_refunds_the_debit_and_is_stored(world):
    svc, _ = world
    r = svc.submit("acme", "k1", {**BODY, "to": "blocked-1"})
    assert r.status == 402 and r.json()["error"] == "declined"
    assert svc.get_account("acme", "acc-1").balance == 10_000
    assert svc.get_transfer("acme", r.json()["transfer"]["id"]).status == "failed"
    assert svc.submit("acme", "k1", {**BODY, "to": "blocked-1"}).replayed


@pytest.mark.parametrize("bad", [
    {**BODY, "amount": "ten"}, {**BODY, "amount": 0}, {**BODY, "amount": True}, {**BODY, "currency": "usd"},
    {**BODY, "to": "\ud800"}, {**BODY, "reference": "\ud800"}, {**BODY, "extra": 1}, ["not", "an", "object"], {k: v for k, v in BODY.items() if k != "to"},
])
def test_malformed_requests_are_400_and_do_not_use_up_the_key(world, bad):
    svc, _ = world
    assert svc.submit("acme", "k1", bad).status == 400
    assert svc.get_key("acme", "k1") is None
    assert svc.submit("acme", "k1", BODY).status == 201


def test_invalid_key_is_400(world):
    svc, _ = world
    assert svc.submit("acme", "has space", BODY).status == 400
    assert svc.submit("acme", "x" * 256, BODY).status == 400
    assert svc.submit("acme", "k1\n", BODY).status == 400
    assert svc.submit("acme", "", BODY).status == 400


@pytest.mark.parametrize("point, left_at", [
    ("before_transfer_created", STARTED),
    ("before_rail_call", TRANSFER_CREATED),
    ("before_rail_sent", TRANSFER_CREATED),
    ("before_finished", RAIL_SENT),
])
def test_crash_before_any_step_is_finished_exactly_once_by_a_retry(world, point, left_at):
    svc, clock = world
    svc.fault = crash_once(point)
    with pytest.raises(Crash):
        svc.submit("acme", "k1", BODY)
    rec = svc.get_key("acme", "k1")
    assert rec.status == IN_PROGRESS and rec.recovery_point == left_at
    assert svc.submit("acme", "k1", BODY).status == 409  # the lease still says "someone is on it"
    clock.advance(5_000)
    final = svc.submit("acme", "k1", BODY)
    assert final.status == 201
    assert len(svc.rail.movements) == 1 and svc.get_account("acme", "acc-1").balance == 9_000
    assert svc.submit("acme", "k1", BODY).body == final.body


@pytest.mark.parametrize("point", ["before_transfer_created", "before_rail_call", "before_rail_sent",
                                   "before_finished"])
def test_recovery_worker_finishes_abandoned_requests(world, point):
    svc, clock = world
    svc.fault = crash_once(point)
    with pytest.raises(Crash):
        svc.submit("acme", "k1", BODY)
    assert svc.recover() == []  # lease not expired yet: the holder may still be working
    clock.advance(5_000)
    done = svc.recover()
    assert [d["status"] for d in done] == [201]
    assert svc.get_key("acme", "k1").status == COMPLETED
    assert len(svc.rail.movements) == 1 and svc.m_recovered.total() == 1
    assert svc.submit("acme", "k1", BODY).replayed


def test_transient_rail_failure_is_503_not_stored_and_resumes(world):
    svc, _ = world
    svc.rail.fail_next(1)
    r = svc.submit("acme", "k1", BODY)
    assert r.status == 503 and ("Retry-After", "1") in r.headers
    rec = svc.get_key("acme", "k1")
    assert rec.status == IN_PROGRESS and rec.recovery_point == TRANSFER_CREATED and rec.locked_until == 0
    again = svc.submit("acme", "k1", BODY)
    assert again.status == 201 and not again.replayed
    assert svc.cluster.count("transfers") == 1 and len(svc.rail.movements) == 1


def test_stalled_holder_is_fenced_after_a_takeover(world):
    svc, clock = world
    stalled = svc.begin("acme", "k1", BODY).handle
    svc.run_local(stalled)
    clock.advance(5_000)
    assert svc.submit("acme", "k1", BODY).status == 201
    with pytest.raises(LeaseLost):
        svc.call_rail(stalled)
    with pytest.raises(LeaseLost):
        svc.run_local(stalled)
    assert len(svc.rail.movements) == 1 and svc.m_fenced.total() == 2


def test_ttl_expiry_makes_a_late_retry_a_new_request(world):
    svc, clock = world
    first = svc.submit("acme", "k1", BODY)
    clock.advance(DAY_MS - 1)
    assert svc.submit("acme", "k1", BODY).replayed
    clock.advance(1)
    late = svc.submit("acme", "k1", BODY)
    assert late.status == 201 and not late.replayed and late.json()["id"] != first.json()["id"]
    assert len(svc.rail.movements) == 2 and svc.m_expired.total() == 1


def test_purge_removes_only_finished_expired_keys(world):
    svc, clock = world
    svc.submit("acme", "done", BODY)
    svc.fault = crash_once("before_rail_call")
    with pytest.raises(Crash):
        svc.submit("acme", "stuck", BODY)
    clock.advance(DAY_MS)
    assert svc.purge_expired() == 1
    assert svc.get_key("acme", "done") is None and svc.get_key("acme", "stuck").status == IN_PROGRESS


def test_reject_policy_answers_409_while_the_first_request_runs():
    rail = ExternalRail()
    rail.gate = threading.Event()
    svc = TransferService(rail=rail, clock=FakeClock(0), conflict_policy="reject")
    svc.put_account("acme", "acc-1", 10_000)
    out = {}
    t = threading.Thread(target=lambda: out.setdefault("first", svc.submit("acme", "k1", BODY)))
    t.start()
    while rail.calls == 0:
        time.sleep(0.001)
    second = svc.submit("acme", "k1", BODY)
    rail.gate.set()
    t.join()
    assert second.status == 409 and ("Retry-After", "1") in second.headers
    assert out["first"].status == 201 and svc.m_conflicts.value(reason="in_progress") == 1


def test_wait_policy_returns_the_first_requests_answer():
    rail = ExternalRail()
    rail.gate = threading.Event()
    svc = TransferService(rail=rail, clock=FakeClock(0), conflict_policy="wait", wait_s=5)
    svc.put_account("acme", "acc-1", 10_000)
    out = {}
    threads = [threading.Thread(target=lambda: out.setdefault("first", svc.submit("acme", "k1", BODY)))]
    threads[0].start()
    while rail.calls == 0:
        time.sleep(0.001)
    threads.append(threading.Thread(target=lambda: out.setdefault("second", svc.submit("acme", "k1", BODY))))
    threads[1].start()
    time.sleep(0.05)
    rail.gate.set()
    for t in threads:
        t.join()
    assert out["second"].replayed and out["second"].body == out["first"].body
    assert len(rail.movements) == 1


def test_wait_policy_gives_up_with_409_after_wait_s():
    rail = ExternalRail()
    rail.gate = threading.Event()
    svc = TransferService(rail=rail, clock=FakeClock(0), conflict_policy="wait", wait_s=0.05)
    svc.put_account("acme", "acc-1", 10_000)
    t = threading.Thread(target=lambda: svc.submit("acme", "k1", BODY))
    t.start()
    while rail.calls == 0:
        time.sleep(0.001)
    assert svc.submit("acme", "k1", BODY).status == 409
    rail.gate.set()
    t.join()


def test_waiting_request_is_counted_once_however_often_it_looks():
    svc = TransferService(clock=FakeClock(0), conflict_policy="wait", wait_s=60)
    svc.put_account("acme", "acc-1", 10_000)
    holder = svc.begin("acme", "k1", BODY).handle
    looks = []

    def wait(timeout):  # stands in for the condition: the holder finishes while we wait the fifth time
        looks.append(timeout)
        if len(looks) == 5:
            svc.drive(holder)

    svc._changed.wait = wait
    assert svc.submit("acme", "k1", BODY).replayed and len(looks) == 5
    assert svc.m_conflicts.value(reason="in_progress") == 0 and svc.m_replays.total() == 1
    assert svc.m_outcomes.value(outcome="in_progress") == 0 and svc.m_outcomes.value(outcome="replay") == 1
    svc.begin("acme", "k2", BODY)
    svc.wait_s = 0
    assert svc.submit("acme", "k2", BODY).status == 409
    assert svc.m_conflicts.value(reason="in_progress") == svc.m_outcomes.value(outcome="in_progress") == 1


@pytest.mark.parametrize("finished", [True, False])
def test_holder_that_lost_its_lease_counts_as_the_answer_it_got(world, finished):
    svc, clock = world

    def take_over(point):
        svc.fault = None
        clock.advance(5_000)
        if finished:
            svc.submit("acme", "k1", BODY)
        else:
            svc.begin("acme", "k1", BODY)

    svc.fault = take_over
    late = svc.submit("acme", "k1", BODY)
    assert (late.status, late.replayed) == ((201, True) if finished else (409, False))
    assert svc.m_replays.total() == finished and svc.m_conflicts.value(reason="in_progress") == (not finished)


def test_worker_that_lost_the_key_does_not_count_it_as_recovered(world):
    svc, clock = world
    svc.begin("acme", "k1", BODY)
    clock.advance(5_000)

    def take_over(point):
        svc.fault = None
        clock.advance(5_000)
        svc.submit("acme", "k1", BODY)

    svc.fault = take_over
    assert len(svc.recover()) == 1
    assert svc.m_recovered.total() == 0 and svc.m_replays.total() == 0 and len(svc.rail.movements) == 1


def test_key_metrics_count_outcomes_and_bytes(world):
    svc, _ = world
    svc.submit("acme", "k1", BODY)
    svc.submit("acme", "k1", BODY)
    svc.submit("acme", "k1", {**BODY, "amount": 5})
    assert svc.m_outcomes.value(outcome="new") == 1 and svc.m_outcomes.value(outcome="replay") == 1
    assert svc.m_replays.total() == 1 and svc.m_conflicts.value(reason="fingerprint_mismatch") == 1
    rec = svc.get_key("acme", "k1")
    assert svc.key_store_bytes() == rec.size_bytes() > len(rec.response.body)
    text = svc.registry.expose()
    assert "idempotency_keys_stored 1" in text and "rail_payouts_total 1" in text


def test_settle_changes_the_transfer_but_not_the_stored_response(world):
    svc, _ = world
    first = svc.submit("acme", "k1", BODY)
    svc.settle("acme", first.json()["id"])
    assert svc.get_transfer("acme", first.json()["id"]).status == "settled"
    assert svc.submit("acme", "k1", BODY).body == first.body
    with pytest.raises(KeyError):
        svc.settle("globex", first.json()["id"])
