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
from idempotency.rail import RailUnavailable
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


class LockSpy:
    """A shard lock that runs ``action`` once, just before somebody gets the lock."""

    def __init__(self, shard, action):
        self.lock, self.action = shard.lock, action
        shard.lock = self

    def __enter__(self):
        action, self.action = self.action, None
        if action:
            action()
        return self.lock.__enter__()

    def __exit__(self, *exc):
        return self.lock.__exit__(*exc)


def moving_client(old_shard):
    """A client that lives on ``old_shard`` of 4 and moves to the fifth."""
    before, after = Cluster(4), Cluster(4)
    after.add_shard()
    names = (f"c{i}" for i in range(10_000))
    return next(c for c in names if before.shard_for(c).shard_id == old_shard and after.shard_for(c).shard_id == 4)


def test_retry_that_waited_for_the_lock_during_a_rebalance_follows_its_client():
    """Bug: a request looked its shard up, waited for that shard's lock, and used the shard although
    add_shard had moved the client in between. It found no account and no key there, answered 404 for a
    transfer that was already paid, and left a key row that nobody could ever find again."""
    client = moving_client(old_shard=1)
    svc = TransferService(Cluster(4), clock=FakeClock(0))
    svc.put_account(client, "acc-1", 10_000)
    first = svc.submit(client, "k1", BODY)
    LockSpy(svc.cluster.shards[1], svc.cluster.add_shard)
    retry = svc.submit(client, "k1", BODY)
    assert svc.cluster.shard_for(client).shard_id == 4
    assert retry.replayed and retry.body == first.body
    assert svc.cluster.count("keys") == 1 and len(svc.rail.movements) == 1


def test_no_request_is_sent_to_the_new_shard_before_the_rows_are_there():
    """Bug: add_shard changed the slot table first and locked the shards afterwards. While it waited for
    a lock, a moved client was routed to the empty new shard: a new request got a 404, which was stored
    and replayed for a day although the account existed."""
    client = moving_client(old_shard=1)
    svc = TransferService(Cluster(4), clock=FakeClock(0))
    svc.put_account(client, "acc-1", 10_000)
    during = []
    LockSpy(svc.cluster.shards[0], lambda: during.append(svc.submit(client, "k1", BODY)))
    svc.cluster.add_shard()
    assert [r.status for r in during] == [201]
    assert svc.submit(client, "k1", BODY).replayed and svc.get_account(client, "acc-1").balance == 9_000


def test_answer_of_a_request_stuck_longer_than_the_ttl_is_still_replayed():
    """Bug: the TTL ran from the creation of the key. After a rail outage longer than the TTL the worker
    finished the transfer and purged its key in the same run. The client, told to retry with the same
    key all along, retried once more and paid twice. The TTL starts when the answer exists."""
    svc, clock = service()
    svc.rail.fail_next(2)
    assert svc.submit("acme", "k1", BODY).status == 503
    clock.advance(DAY_MS + 1)
    assert svc.submit("acme", "k1", BODY).status == 503
    svc.recover()
    svc.purge_expired()
    clock.advance(60_000)
    assert svc.submit("acme", "k1", BODY).replayed and len(svc.rail.movements) == 1


def test_token_of_a_forgotten_key_does_not_fit_the_next_request_with_that_key():
    """Bug: tokens start at 1 for every new row. A holder that stalled until its key had been finished by
    others, had expired and was used again, still had a fitting token 1. It recorded its old rail
    answer on the new transfer, which was then reported as paid and never sent."""
    svc, clock = service(ttl_ms=60_000)
    stalled = svc.begin("acme", "k1", BODY).handle
    svc.run_local(stalled)
    old_answer = svc.call_rail(stalled)
    clock.advance(5_000)
    assert svc.submit("acme", "k1", BODY).status == 201
    clock.advance(60_000)
    new = svc.begin("acme", "k1", BODY).handle
    svc.run_local(new)
    assert new.token == stalled.token == 1
    with pytest.raises(LeaseLost):
        svc.record_rail(stalled, old_answer)
    assert svc.drive(stalled).status == 409 and not svc.release(stalled)
    assert svc.drive(new).status == 201 and len(svc.rail.movements) == 2
    assert not svc.drive(stalled).replayed  # the answer of the new request is not the old one's


def test_request_without_a_key_is_never_taken_for_a_retry():
    """Bug: requests without a key got the made-up keys auto-1, auto-2, ... in the same name space as the
    clients' own keys. A client that had used "auto-1" itself then got a replay for a new transfer."""
    svc, _ = service()
    for key in [f"auto-{i}" for i in range(5)] + ["no-key", "1"]:
        svc.submit("acme", key, BODY)
    before = len(svc.rail.movements)
    assert not svc.submit("acme", None, BODY).replayed and not svc.submit("acme", None, BODY).replayed
    assert len(svc.rail.movements) == before + 2


def test_keys_that_keep_failing_do_not_keep_the_worker_from_the_others():
    """Bug: every worker run took the first 100 stale keys, shard by shard. With one destination bank
    down, 100 failing keys on shard 0 filled every run, and a crashed request on another shard stayed
    debited and unsent for as long as the bank was down."""

    class OneBankDown(ExternalRail):
        def send(self, transfer_id, to, amount, currency):
            if to == "down":
                raise RailUnavailable(to)
            return super().send(transfer_id, to, amount, currency)

    clock = FakeClock(0)
    svc = TransferService(Cluster(4), OneBankDown(), clock, lease_ms=5_000)
    cluster = svc.cluster
    first = next(f"c{i}" for i in range(100) if cluster.shard_for(f"c{i}").shard_id == 0)
    last = next(f"c{i}" for i in range(100) if cluster.shard_for(f"c{i}").shard_id == 3)
    svc.put_account(first, "acc-1", 10**6)
    svc.put_account(last, "acc-1", 10**6)
    for i in range(100):
        assert svc.submit(first, f"k{i}", {**BODY, "to": "down"}).status == 503
    svc.run_local(svc.begin(last, "crashed", BODY).handle)
    clock.advance(5_000)
    for _ in range(2):
        svc.recover(limit=100)
        clock.advance(1_000)
    assert svc.submit(last, "crashed", BODY).replayed and len(svc.rail.movements) == 1


def test_one_key_that_raises_does_not_stop_the_recovery_worker():
    """Bug: any error but RailUnavailable (a TimeoutError of a real rail client) ended the worker thread
    for good. Nothing was recovered or purged any more, and /health still said ok."""

    class TimesOutOnce(ExternalRail):
        def send(self, *args):
            if not self.calls:
                self.calls = 1
                raise TimeoutError("the rail did not answer")
            return super().send(*args)

    svc, clock = service(rail=TimesOutOnce())
    for key in ("a", "b"):
        svc.run_local(svc.begin("acme", key, BODY).handle)
    clock.advance(5_000)
    assert [d["key"] for d in svc.recover()] == ["b"]
    clock.advance(5_000)
    assert [d["key"] for d in svc.recover()] == ["a"]
    assert len(svc.rail.movements) == 2 and svc.m_recovered.total() == 2
