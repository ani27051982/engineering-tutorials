"""The repository port's contract: one suite, every persistence adapter must pass it.

The core only ever talks to a unit of work (``accounts``, ``payouts``,
``commands``, ``outbox``, ``commit``). If an adapter passes this suite, the
core's behaviour on it is the behaviour its unit tests proved on the
in-memory adapter. Adapters checked: in-memory, sqlite3 in memory, sqlite3
in a file (with a reopen), 4 in-memory shards and 3 sqlite3 shards in files.

Author: Animesh Kumar Dubey
"""

import pytest

from bank.adapters.memory import MemoryBackend, memory_store
from bank.adapters.sqlite_store import SqliteBackend, sqlite_store
from bank.adapters.store import Store
from bank.domain.errors import AccountExists, ConcurrencyConflict, DuplicateCommand
from bank.domain.model import FAILED, MAX_AMOUNT, PENDING, SUCCEEDED, Account, CommandRecord, Event, Payout

pytestmark = pytest.mark.contract

ADAPTERS = ["memory", "sqlite-memory", "sqlite-file", "memory-4-shards", "sqlite-3-shards"]


@pytest.fixture(params=ADAPTERS)
def store(request, tmp_path):
    kind = request.param
    if kind == "memory":
        s = memory_store()
    elif kind == "sqlite-memory":
        s = sqlite_store()
    elif kind == "sqlite-file":
        s = sqlite_store(directory=tmp_path)
    elif kind == "memory-4-shards":
        s = memory_store(4)
    else:
        s = sqlite_store(3, directory=tmp_path)
    s.contract_kind = kind
    s.new_backend = (lambda n: MemoryBackend(f"memory-{n}")) if kind.startswith("memory") else (
        lambda n: SqliteBackend(tmp_path / f"extra-{n}.db", name=f"sqlite-{n}"))
    yield s
    s.close()


def open_account(store, account_id, balance=0, currency="USD"):
    with store() as uow:
        acct = Account(account_id, account_id.title(), currency)
        if balance:
            uow.accounts.append_entry(acct.apply(balance, "opening", 0))
        uow.accounts.add(acct)
        uow.commit()


def move(store, src, dst, amount, ref):
    with store() as uow:
        a, b = uow.accounts.get(src), uow.accounts.get(dst)
        uow.accounts.append_entry(a.apply(-amount, ref, 1))
        uow.accounts.append_entry(b.apply(amount, ref, 1))
        uow.accounts.save(a)
        uow.accounts.save(b)
        uow.commit()


def test_add_then_get_returns_an_equal_account_with_version_1(store):
    open_account(store, "alice", 1_000)
    with store() as uow:
        acct = uow.accounts.get("alice")
    assert (acct.id, acct.owner, acct.currency, acct.balance, acct.version) == ("alice", "Alice", "USD", 1_000, 1)


def test_get_of_a_missing_account_is_none(store):
    with store() as uow:
        assert uow.accounts.get("nobody") is None


def test_adding_a_taken_id_raises_account_exists(store):
    open_account(store, "alice")
    with pytest.raises(AccountExists):
        open_account(store, "alice")


def test_reads_are_copies_and_uncommitted_changes_are_invisible(store):
    open_account(store, "alice", 1_000)
    with store() as uow:
        acct = uow.accounts.get("alice")
        acct.balance = 1
        uow.accounts.save(acct)
        with store() as other:
            assert other.accounts.get("alice").balance == 1_000
    # leaving the block without commit is a rollback
    with store() as uow:
        assert uow.accounts.get("alice").balance == 1_000


def test_commit_applies_every_write_and_bumps_versions(store):
    open_account(store, "alice", 1_000)
    open_account(store, "bob")
    move(store, "alice", "bob", 300, "t1")
    with store() as uow:
        a, b = uow.accounts.get("alice"), uow.accounts.get("bob")
        assert (a.balance, a.version, b.balance, b.version) == (700, 2, 300, 2)
        assert [(e.n, e.ref, e.amount, e.balance_after) for e in uow.accounts.entries("alice")] == [
            (1, "opening", 1_000, 1_000), (2, "t1", -300, 700)]


def test_a_stale_save_raises_concurrency_conflict_and_writes_nothing(store):
    open_account(store, "alice", 1_000)
    open_account(store, "bob")
    with store() as slow:
        a, b = slow.accounts.get("alice"), slow.accounts.get("bob")
        move(store, "alice", "bob", 100, "fast")  # someone else commits first
        slow.accounts.append_entry(a.apply(-200, "slow", 2))
        slow.accounts.append_entry(b.apply(200, "slow", 2))
        slow.accounts.save(a)
        slow.accounts.save(b)
        with pytest.raises(ConcurrencyConflict):
            slow.commit()
    with store() as uow:
        assert uow.accounts.get("alice").balance == 900 and uow.accounts.get("bob").balance == 100
        assert [e.ref for e in uow.accounts.entries("bob")] == ["fast"]


def test_save_of_a_row_this_unit_of_work_never_read_is_a_programming_error(store):
    open_account(store, "alice")
    with store() as uow, pytest.raises(ValueError):
        uow.accounts.save(Account("alice", "Alice", "USD"))


def test_a_second_record_for_the_same_key_raises_duplicate_command(store):
    rec = CommandRecord("alice", "k1", "fp", "completed", None, {"id": "t1"})
    with store() as uow:
        uow.commands.add(rec)
        uow.commit()
    with store() as uow:
        uow.commands.add(CommandRecord("alice", "k1", "fp", "completed", None, {"id": "t2"}))
        with pytest.raises(DuplicateCommand):
            uow.commit()
    with store() as uow:
        got = uow.commands.get("alice", "k1")
    assert (got.body, got.version) == ({"id": "t1"}, 1)


def test_command_records_round_trip_and_update_with_versions(store):
    with store() as uow:
        uow.commands.add(CommandRecord("alice", "p1", "fp", PENDING, None, {"payout_id": "po_1", "status": PENDING}))
        uow.commit()
    with store() as uow:
        rec = uow.commands.get("alice", "p1")
        rec.status, rec.code, rec.body = "rejected", "payment_declined", {"id": "po_1", "status": FAILED}
        uow.commands.save(rec)
        uow.commit()
    with store() as uow:
        rec = uow.commands.get("alice", "p1")
    assert (rec.status, rec.code, rec.body, rec.version) == ("rejected", "payment_declined",
                                                           {"id": "po_1", "status": FAILED}, 2)


def test_pending_payouts_are_listed_oldest_first_and_leave_the_list_when_finished(store):
    for i, acct in enumerate(["alice", "bob", "carol"]):
        open_account(store, acct, 1_000)
        with store() as uow:
            uow.payouts.add(Payout(f"po_{i}", acct, "acme", 10, "USD", updated_ms=100 - i))
            uow.commit()
    with store() as uow:
        assert [p.id for p in uow.payouts.pending(10)] == ["po_2", "po_1", "po_0"]
        assert [p.id for p in uow.payouts.pending(1)] == ["po_2"]
        p = uow.payouts.get("bob", "po_1")
        p.status, p.external_ref = SUCCEEDED, "TXN1"
        uow.payouts.save(p)
        uow.commit()
    with store() as uow:
        assert [p.id for p in uow.payouts.pending(10)] == ["po_2", "po_0"]
        assert uow.payouts.get("bob", "po_1").external_ref == "TXN1"


def test_outbox_events_commit_with_the_change_and_mark_sent_removes_them(store):
    open_account(store, "alice", 1_000)
    with store() as uow:
        uow.outbox.add(Event("ev2", "alice", "transfer.sent", {"amount": 5}, created_ms=2))
        uow.outbox.add(Event("ev1", "alice", "account.opened", {"balance": 1}, created_ms=1))
        with store() as other:
            assert other.outbox.pending(10) == []  # not committed yet
        uow.commit()
    with store() as uow:
        events = uow.outbox.pending(10)
        assert [(e.id, e.payload) for e in events] == [("ev1", {"balance": 1}), ("ev2", {"amount": 5})]
        uow.outbox.mark_sent(events[:1])
        uow.commit()
    with store() as uow:
        assert [e.id for e in uow.outbox.pending(10)] == ["ev2"]


def test_a_transfer_between_shards_commits_on_both_or_neither(store):
    ids = [f"acc-{i}" for i in range(40)]
    for i in ids:
        open_account(store, i, 100)
    src, dst = next(((a, b) for a in ids for b in ids if store.shard_of(a) != store.shard_of(b)), (ids[0], ids[1]))
    shards = len({store.shard_of(src), store.shard_of(dst)})
    prepared = []

    def crash_after_the_last_prepare(point):
        if point.startswith("prepared:"):
            prepared.append(point)
            if len(prepared) == shards:
                raise RuntimeError("crash between prepare and commit")

    store.fault = crash_after_the_last_prepare
    with pytest.raises(RuntimeError):
        move(store, src, dst, 60, "x")
    store.fault = None
    with store() as uow:
        assert (uow.accounts.get(src).balance, uow.accounts.get(dst).balance) == (100, 100)
    move(store, src, dst, 60, "x")  # and the shards are not left locked or half-prepared
    with store() as uow:
        assert (uow.accounts.get(src).balance, uow.accounts.get(dst).balance) == (40, 160)


def test_a_commit_that_broke_off_after_its_first_shard_is_finished_by_the_next_one(store):
    ids = [f"acc-{i}" for i in range(40)]
    for i in ids:
        open_account(store, i, 100)
    src, dst = next(((a, b) for a in ids for b in ids if store.shard_of(a) != store.shard_of(b)), (ids[0], ids[1]))

    def fail_after_the_first_commit(point):
        if point.startswith("committed:"):
            store.fault = None
            raise RuntimeError("the second shard's disk is full")

    store.fault = fail_after_the_first_commit
    with pytest.raises(RuntimeError):
        move(store, src, dst, 60, "x")
    move(store, ids[2], ids[3], 1, "y")  # any later commit finishes the first one before its own work
    with store() as uow:
        assert (uow.accounts.get(src).balance, uow.accounts.get(dst).balance) in ((40, 160), (39, 160), (40, 161))
        assert [e.amount for e in uow.accounts.entries(dst) if e.ref == "x"] == [60]
    assert sum(a.balance for a in store.all_accounts()) == 4_000
    assert store.recover() == 0  # nothing is applied twice


def test_the_largest_allowed_balance_is_stored_exactly(store):
    open_account(store, "rich", MAX_AMOUNT)
    with store() as uow:
        assert uow.accounts.get("rich").balance == MAX_AMOUNT
        assert uow.accounts.entries("rich")[0].balance_after == MAX_AMOUNT


def test_rebalancing_keeps_every_row_reachable(store):
    for i in range(30):
        open_account(store, f"acc-{i}", 100)
    with store() as uow:
        uow.commands.add(CommandRecord("acc-3", "k", "fp", "completed", None, {"id": "t"}))
        uow.payouts.add(Payout("po_1", "acc-3", "acme", 10, "USD"))
        uow.outbox.add(Event("ev1", "acc-3", "x", {}))
        uow.commit()
    store.add_shard(store.new_backend(len(store.backends)))
    with store() as uow:
        assert sum(uow.accounts.get(f"acc-{i}").balance for i in range(30)) == 3_000
        assert uow.commands.get("acc-3", "k").body == {"id": "t"}
        assert [p.id for p in uow.payouts.pending(10)] == ["po_1"]
        assert [e.id for e in uow.outbox.pending(10)] == ["ev1"]
        assert len(uow.accounts.entries("acc-3")) == 1


def test_sqlite_file_survives_a_reopen(tmp_path):
    s = sqlite_store(2, directory=tmp_path)
    open_account(s, "alice", 700)
    s.close()
    again = sqlite_store(2, directory=tmp_path)
    with again() as uow:
        assert uow.accounts.get("alice").balance == 700
    again.close()


def test_the_store_is_the_core_unit_of_work_factory():
    assert isinstance(memory_store(), Store) and callable(memory_store())
