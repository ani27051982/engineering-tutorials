"""Unit tests for mongodb/transactions: transaction options and topology helpers.

Author: Animesh Kumar Dubey
"""

import pytest
from pymongo import ReadPreference

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "transactions" / "transactions.py")


def test_transaction_options():
    opts = lesson.TXN_OPTIONS
    assert opts["read_concern"].level == "snapshot"
    assert opts["write_concern"].document == {"w": "majority"}
    assert opts["read_preference"] == ReadPreference.PRIMARY


def test_is_mongos():
    assert lesson.is_mongos({"msg": "isdbgrid", "isWritablePrimary": True})
    assert not lesson.is_mongos({"setName": "rs0", "isWritablePrimary": True})


def test_shard_collection_command():
    assert lesson.shard_collection_command("shop.orders", "customer_id", hashed=True) == {
        "shardCollection": "shop.orders",
        "key": {"customer_id": "hashed"},
    }
    assert lesson.shard_collection_command("shop.orders", "order_date", hashed=False)["key"] == {"order_date": 1}


class FakeResult:
    def __init__(self, matched):
        self.matched_count = matched


class FakeCollection:
    def __init__(self, matched=1):
        self.calls, self.matched = [], matched

    def update_one(self, flt, upd, session=None):
        self.calls.append(("update", flt, upd))
        return FakeResult(self.matched)

    def insert_one(self, doc, session=None):
        self.calls.append(("insert", doc))


class FakeDb:
    def __init__(self, matched):
        self.wallets, self.ledger = FakeCollection(matched), FakeCollection()


def test_transfer_checks_the_balance_in_the_filter():
    db = FakeDb(matched=1)
    lesson.transfer_steps(db, None, 1, 2, 50)
    debit = db.wallets.calls[0]
    assert debit[1] == {"_id": 1, "balance": {"$gte": 50}}
    assert debit[2] == {"$inc": {"balance": -50}}
    assert db.ledger.calls == [("insert", {"from": 1, "to": 2, "amount": 50})]


def test_transfer_raises_and_stops_when_funds_are_short():
    db = FakeDb(matched=0)
    with pytest.raises(lesson.InsufficientFunds):
        lesson.transfer_steps(db, None, 1, 2, 50)
    assert len(db.wallets.calls) == 1 and db.ledger.calls == []
