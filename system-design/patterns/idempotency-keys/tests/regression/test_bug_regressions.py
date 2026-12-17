"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

import threading
import time

import pytest

from idempotency import Cluster, Crash, ExternalRail, FakeClock, TransferService
from idempotency.consistency import duplicate_race
from idempotency.consumer import DedupeWindowConsumer, Message
from idempotency.model import IN_PROGRESS
from idempotency.placement import run as placement_run
from idempotency.service import DAY_MS, LeaseLost

pytestmark = pytest.mark.regression

BODY = {"from_account": "acc-1", "to": "ext-1", "amount": 1_000, "currency": "USD"}


def service(**kw):
    clock = FakeClock(0)
    svc = TransferService(clock=clock, lease_ms=5_000, **kw)
    svc.put_account("acme", "acc-1", 10_000)
    return svc, clock


def crash_once(point):
    fired = []

    def fault(p):
        if p == point and not fired:
            fired.append(p)
            raise Crash(p)

    return fault


def test_replay_returns_stored_bytes_not_a_rebuilt_response():
    """Bug: the replay re-rendered the transfer as it is *now*. After settlement the retry
    said "settled" instead of what the first answer said, and clients comparing answers
    (or signing them) saw two different responses for one request."""
    svc, _ = service()
    first = svc.submit("acme", "k1", BODY)
    svc.settle("acme", first.json()["id"])
    assert svc.submit("acme", "k1", BODY).body == first.body


def test_reused_key_with_different_body_is_rejected_not_replayed():
    """Bug: a key reused for a different transfer got the first transfer's 201, so the
    client believed the second transfer happened. It must be 422 and run nothing."""
    svc, _ = service()
    svc.submit("acme", "k1", BODY)
    r = svc.submit("acme", "k1", {**BODY, "amount": 2_000})
    assert r.status == 422 and not r.replayed and svc.cluster.count("transfers") == 1


def test_same_key_from_two_clients_does_not_leak_the_other_clients_response():
    """Bug: keys were stored by key alone. Two clients that both use "order-1" as a key
    collided: the second got the first client's transfer (another company's data)."""
    svc, _ = service()
    svc.put_account("globex", "acc-1", 10_000)
    a = svc.submit("acme", "order-1", BODY)
    b = svc.submit("globex", "order-1", BODY)
    assert not b.replayed and b.json()["id"] != a.json()["id"]


def test_fingerprint_ignores_json_key_order_and_spacing():
    """Bug: the fingerprint hashed the raw body bytes. A client library that re-serialised
    the body on retry (other key order) got 422 for its own honest retry."""
    svc, _ = service()
    svc.submit("acme", "k1", BODY)
    assert svc.submit("acme", "k1", dict(reversed(list(BODY.items())))).replayed


def test_validation_error_does_not_burn_the_key():
    """Bug: a 400 was stored under the key, so after fixing the body the client had to
    invent a new key (and lost the protection for the fixed request)."""
    svc, _ = service()
    assert svc.submit("acme", "k1", {**BODY, "amount": "1000"}).status == 400
    assert svc.submit("acme", "k1", BODY).status == 201


def test_transient_rail_failure_is_not_stored_as_final():
    """Bug: the 503 from a rail outage was stored and replayed forever, so the transfer
    never happened although the account had been debited. Transient errors must leave
    the key resumable at its recovery point."""
    svc, _ = service()
    svc.rail.fail_next(1)
    assert svc.submit("acme", "k1", BODY).status == 503
    assert svc.submit("acme", "k1", BODY).status == 201
    assert len(svc.rail.movements) == 1 and svc.get_account("acme", "acc-1").balance == 9_000


def test_purge_never_deletes_an_in_progress_key():
    """Bug: the TTL purge deleted keys by age, including one stuck in progress after the
    rail had moved the money. The retry then found no key, ran the transfer again and
    paid twice. Only finished keys may expire."""
    svc, clock = service(fault=crash_once("before_rail_sent"))
    with pytest.raises(Crash):
        svc.submit("acme", "k1", BODY)
    clock.advance(2 * DAY_MS)
    svc.purge_expired()
    assert svc.get_key("acme", "k1").status == IN_PROGRESS
    assert svc.submit("acme", "k1", BODY).status == 201
    assert len(svc.rail.movements) == 1


def test_stalled_request_cannot_finish_after_its_lease_was_taken_over():
    """Bug: steps did not check the lease token. A request that stalled (GC pause, slow
    disk) past its lease woke up after a retry had taken the key over and finished it,
    and wrote its own result on top. The token is a fencing token: checked in the same
    transaction that advances the record."""
    svc, clock = service()
    stalled = svc.begin("acme", "k1", BODY).handle
    svc.run_local(stalled)
    clock.advance(5_000)
    winner = svc.submit("acme", "k1", BODY)
    with pytest.raises(LeaseLost):
        svc.call_rail(stalled)
    assert svc.get_key("acme", "k1").response.body == winner.body and len(svc.rail.movements) == 1


def test_rebalance_must_move_keys_with_accounts():
    """Bug: a rebalance copied accounts and transfers to the new shard but not the keys.
    Retries for moved clients found no key there and ran again."""
    for move_keys, extra in ((True, 0), (False, None)):
        svc = TransferService(Cluster(4), ExternalRail(), FakeClock(0))
        clients = [f"c{i}" for i in range(80)]
        for c in clients:
            svc.put_account(c, "acc-1", 10_000)
            svc.submit(c, "k1", {**BODY, "reference": c})
        svc.cluster.add_shard(move_keys=move_keys)
        before = len(svc.rail.movements)
        for c in clients:
            svc.submit(c, "k1", {**BODY, "reference": c})
        if extra is not None:
            assert len(svc.rail.movements) - before == extra
        else:
            assert len(svc.rail.movements) - before > 0


def test_crash_between_rail_call_and_record_needs_a_downstream_key():
    """Bug: the rail call did not pass the transfer id as its own idempotency key. A crash
    after the rail paid but before the answer was recorded made the recovery pay again."""
    for dedupe, payouts in ((True, 1), (False, 2)):
        svc, clock = service(rail=ExternalRail(dedupe=dedupe), fault=crash_once("before_rail_sent"))
        with pytest.raises(Crash):
            svc.submit("acme", "k1", BODY)
        clock.advance(5_000)
        svc.recover()
        assert len(svc.rail.movements) == payouts


def test_key_claim_on_a_lagging_replica_lets_duplicates_through():
    """Bug: the key lookup was moved to a read replica "to save the primary". Two
    duplicates 10 ms apart both read "absent" from a replica 50 ms behind and both ran.
    The claim must be a compare-and-set on the key's primary."""
    assert duplicate_race(lag_ms=50, gap_ms=10)["requests_that_ran"] == {
        "check_then_insert_on_replica": 2, "compare_and_set_on_primary": 1}


def test_key_must_live_on_the_accounts_shard_or_use_two_phase():
    """Bug: keys were moved to their own shard (sharded by key hash) and the debit and the
    recovery point committed separately. A crash between them debited twice."""
    assert placement_run("separate_naive", "after_debit")["debits"] == 2
    assert placement_run("colocated", "after_debit")["debits"] == 1
    assert placement_run("separate_two_phase", "after_debit")["debits"] == 1


def test_expired_key_is_a_new_request_so_ttl_must_outlast_retries():
    """Bug: the TTL was cut to one minute to save storage; phones that came back online
    later retried and paid twice. This pins the meaning of the TTL."""
    svc, clock = service(ttl_ms=60_000)
    svc.submit("acme", "k1", BODY)
    clock.advance(60_000)
    assert not svc.submit("acme", "k1", BODY).replayed
    assert len(svc.rail.movements) == 2


def test_dedupe_window_shorter_than_redelivery_delay_applies_twice():
    """Bug: the consumer's dedupe table kept ids for 10 s, but a partition rebalance
    replayed messages 20 minutes old. The window must cover the broker's longest
    redelivery delay, or the effect must be naturally idempotent."""
    clock = FakeClock(0)
    c = DedupeWindowConsumer(clock, window_ms=10_000)
    msg = Message("m1", "a", 1, 10)
    c.handle(msg)
    clock.advance(20 * 60_000)
    c.handle(msg)
    assert c.balances == {"a": 20}


def test_waiting_duplicate_takes_over_when_the_holder_gives_up_after_a_503():
    """Bug: with conflict_policy="wait", a waiter only woke when the holder *finished*.
    When the holder released the key after a rail outage, the waiter slept until its
    timeout and answered 409 although the key was free to resume."""
    rail = ExternalRail()
    rail.gate = threading.Event()
    rail.fail_next(1)
    svc = TransferService(rail=rail, clock=FakeClock(0), conflict_policy="wait", wait_s=5)
    svc.put_account("acme", "acc-1", 10_000)
    out = {}
    first = threading.Thread(target=lambda: out.setdefault("first", svc.submit("acme", "k1", BODY)))
    # The first call fails at once (503) only after the waiter is waiting: hold it at the claim.
    svc_begin = svc.begin
    claimed = threading.Event()
    release = threading.Event()

    def slow_begin(*args):
        result = svc_begin(*args)
        if not claimed.is_set():
            claimed.set()
            release.wait(5)
        return result

    svc.begin = slow_begin
    first.start()
    claimed.wait(5)
    second = threading.Thread(target=lambda: out.setdefault("second", svc.submit("acme", "k1", BODY)))
    second.start()
    time.sleep(0.05)
    rail.gate.set()
    release.set()
    first.join()
    second.join()
    assert out["first"].status == 503 and out["second"].status == 201
    assert len(rail.movements) == 1
