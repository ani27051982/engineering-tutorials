"""Unit tests for shards (atomic transactions) and the cluster (slots, routing, rebalancing).

Author: Animesh Kumar Dubey
"""

import subprocess
import sys

import pytest

from idempotency import Cluster, FakeClock, TransferService, slot_of
from idempotency.model import Account
from idempotency.storage import Shard

pytestmark = pytest.mark.unit


def test_transaction_commits_all_writes_or_none():
    shard = Shard(0)
    with shard.transaction() as tx:
        tx.put("accounts", "a", Account("c", "a", 10, "USD"))
    with pytest.raises(RuntimeError):
        with shard.transaction() as tx:
            tx.put("accounts", "a", Account("c", "a", 0, "USD"))
            tx.put("accounts", "b", Account("c", "b", 5, "USD"))
            raise RuntimeError("crash inside the transaction")
    assert shard.get("accounts", "a").balance == 10 and shard.get("accounts", "b") is None


def test_transaction_reads_its_own_writes_and_deletes():
    shard = Shard(0)
    with shard.transaction() as tx:
        tx.put("accounts", "a", Account("c", "a", 1, "USD"))
        assert tx.get("accounts", "a").balance == 1
        tx.delete("accounts", "a")
        assert tx.get("accounts", "a") is None
    assert shard.get("accounts", "a") is None


def test_slot_of_is_stable_across_processes():
    here = [slot_of(f"client-{i}") for i in range(20)]
    code = "from idempotency import slot_of; print([slot_of(f'client-{i}') for i in range(20)])"
    out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True,
                         env={"PYTHONHASHSEED": "123", "PYTHONPATH": "."}).stdout
    assert out.strip() == str(here)


def test_all_rows_of_a_client_live_on_one_shard():
    svc = TransferService(Cluster(4), clock=FakeClock(0))
    for c in ("a", "b", "c", "d", "e"):
        svc.put_account(c, "acc-1", 1_000)
        svc.submit(c, "k1", {"from_account": "acc-1", "to": "x", "amount": 1, "currency": "USD"})
        shard = svc.cluster.shard_for(c)
        assert shard.get("accounts", (c, "acc-1")) and shard.get("keys", (c, "k1"))
        assert [t for t in shard.rows("transfers") if t.client_id == c]


def test_add_shard_moves_whole_slots_and_balances_them():
    cluster = Cluster(4)
    stats = cluster.add_shard()
    counts = [len(cluster.slots_of(s)) for s in range(5)]
    assert sum(counts) == 64 and max(counts) - min(counts) <= 1
    assert stats["slots_moved"] == counts[4] == 12


def test_add_shard_moves_keys_with_their_accounts():
    svc = TransferService(Cluster(4), clock=FakeClock(0))
    clients = [f"c{i}" for i in range(60)]
    for c in clients:
        svc.put_account(c, "acc-1", 1_000)
        svc.submit(c, "k1", {"from_account": "acc-1", "to": "x", "amount": 1, "currency": "USD"})
    stats = svc.cluster.add_shard()
    assert stats["rows_moved"]["keys"] == stats["rows_moved"]["accounts"] > 0
    for c in clients:
        shard = svc.cluster.shard_for(c)
        assert shard.get("keys", (c, "k1")) is not None and shard.get("accounts", (c, "acc-1")) is not None
    assert svc.cluster.count("keys") == 60


def test_in_progress_index_moves_with_the_key():
    clock = FakeClock(0)
    svc = TransferService(Cluster(1), clock=clock, lease_ms=10)
    clients = [f"c{i}" for i in range(40)]
    for c in clients:
        svc.put_account(c, "acc-1", 1_000)
        svc.begin(c, "k1", {"from_account": "acc-1", "to": "x", "amount": 1, "currency": "USD"})
    svc.cluster.add_shard()
    assert sum(len(s.in_progress_keys()) for s in svc.cluster.shards) == 40
    clock.advance(10)
    assert len(svc.recover()) == 40 and svc.cluster.count("transfers") == 40


def test_cluster_rejects_bad_sizes():
    with pytest.raises(ValueError):
        Cluster(0)
    with pytest.raises(ValueError):
        Cluster(8, slots=4)
