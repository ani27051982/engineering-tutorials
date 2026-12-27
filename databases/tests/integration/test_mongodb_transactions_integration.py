"""Integration tests for mongodb/transactions: commit, abort, isolation, conflicts, topology.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "transactions" / "transactions.py")


@pytest.fixture
def db():
    require("mongodb")
    client = MongoClient(os.environ.get("MONGODB_URL", lesson.DEFAULT_URL))
    client.drop_database(lesson.DB_NAME)
    database = client[lesson.DB_NAME]
    lesson.seed(database)
    yield database
    client.drop_database(lesson.DB_NAME)
    client.close()


def test_transfer_commits(db):
    assert lesson.transfer(db.client, db, 1, 3, 200) == "committed"
    assert lesson.balances(db) == {1: 300, 2: 300, 3: 200}
    assert db.ledger.count_documents({}) == 1


def test_failed_transfer_changes_nothing(db):
    assert lesson.transfer(db.client, db, 2, 3, 1000).startswith("aborted")
    assert lesson.balances(db) == {1: 500, 2: 300, 3: 0}
    assert db.ledger.count_documents({}) == 0


def test_transfer_to_a_missing_wallet_takes_no_money(db):
    """An update that matches nothing is no error: unchecked, the debit commits and the credit is lost."""
    assert lesson.transfer(db.client, db, 1, 99, 200) == "aborted: wallet 99 does not exist"
    assert lesson.balances(db) == {1: 500, 2: 300, 3: 0}
    assert db.ledger.count_documents({}) == 0


@pytest.mark.parametrize("amount", [0, -50])
def test_transfer_refuses_an_amount_that_is_not_positive(db, amount):
    """-50 passes the balance check of any wallet and would pull money out of the target."""
    with pytest.raises(ValueError):
        lesson.transfer(db.client, db, 3, 1, amount)
    assert lesson.balances(db) == {1: 500, 2: 300, 3: 0}


def test_abort_rolls_back(db):
    inside = lesson.manual_abort(db.client, db)
    assert inside == {1: 400, 2: 300, 3: 100}
    assert lesson.balances(db) == {1: 500, 2: 300, 3: 0}


def test_snapshot_isolation(db):
    assert [v for _, v in lesson.isolation_snapshots(db.client, db)] == [50, 0, 50]


def test_write_conflict_is_transient(db):
    assert lesson.write_conflict(db.client, db) == {"code": 112, "codeName": "WriteConflict", "TransientTransactionError": True}
    assert lesson.balances(db)[2] == 300  # both aborted


def test_with_transaction_retries(db):
    assert lesson.retried_by_with_transaction(db.client, db) == 2
    assert lesson.balances(db)[1] == 511


def test_replica_set_facts(db):
    summary = lesson.replica_set_summary(db.client)
    assert summary["setName"] and summary["isWritablePrimary"] is True
    assert summary["is_mongos"] is False
    assert ("PRIMARY", 1.0) in summary["status.members"]


def test_read_preferences(db):
    results = dict(lesson.read_preference_results(db.client))
    assert results["primary"] == "served" and results["secondaryPreferred"] == "served"
    # one member and no secondary: only true on a single-member set like docker-compose's
    if len(lesson.replica_set_summary(db.client)["status.members"]) == 1:
        assert results["secondary"] == "no member matches"
