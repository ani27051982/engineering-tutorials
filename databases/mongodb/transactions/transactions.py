"""Transactions, read and write concerns, replica sets and sharding in MongoDB.

What this lesson teaches
    A single-document write in MongoDB is always atomic, which is why embedding removes the
    need for most transactions. When one business action touches several documents (move
    store credit from one customer to another and log it), use a multi-document
    transaction: it needs a replica set (or a sharded cluster), and runs inside a session.

    - session.with_transaction(callback): commits, aborts on an exception, and retries the
      whole callback on TransientTransactionError and the commit on
      UnknownTransactionCommitResult. This is the API to use.
    - start_transaction / commit_transaction / abort_transaction by hand.
    - snapshot isolation: nobody outside sees the writes until commit.
    - write conflicts fail fast with WriteConflict (code 112), labelled
      TransientTransactionError, instead of waiting for a lock.
    - read concern (local, majority, snapshot), write concern (w: 1, w: "majority", j) and
      read preference (primary, secondary, ...), and what a one-member replica set reports.
    - sharding: why its commands only exist on mongos (the README has a docker-compose
      sketch of a sharded cluster).

Gotchas worth remembering
    - Pass session=... to EVERY operation inside the transaction. An operation without it
      runs outside the transaction and is not rolled back.
    - Keep transactions short: the default transactionLifetimeLimitSeconds is 60, and
      every open transaction pins cache (WiredTiger) memory.
    - Do not catch and swallow exceptions inside the with_transaction callback: an
      exception is how the callback asks for an abort, and how retries are triggered.
    - The callback may run more than once, so it must not have side effects outside the
      database (sending an email, charging a card) unless they are idempotent.

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/transactions/transactions.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import sys

from pymongo import MongoClient, ReadPreference
from pymongo.errors import OperationFailure, ServerSelectionTimeoutError
from pymongo.read_concern import ReadConcern
from pymongo.write_concern import WriteConcern

DB_NAME = "t_mongodb_transactions"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"

# Store credit per customer (the shop's customers 1 to 3).
WALLETS = [
    {"_id": 1, "name": "Acme Retail", "balance": 500},
    {"_id": 2, "name": "Bharat Traders", "balance": 300},
    {"_id": 3, "name": "Cedar Books", "balance": 0},
]


class InsufficientFunds(Exception):
    """Raised inside the callback to make with_transaction abort."""


class UnknownWallet(Exception):
    """The credit matched no document: abort, or the money would leave one wallet and reach none."""


def seed(db) -> None:
    db.wallets.insert_many([dict(w) for w in WALLETS])
    # Create the ledger before any transaction: creating a collection inside a transaction
    # is allowed since 4.4, but not with every write concern, and it is clearer outside.
    db.create_collection("ledger")


def balances(db, session=None) -> dict:
    return {w["_id"]: w["balance"] for w in db.wallets.find({}, session=session).sort("_id", 1)}


# ---------------------------------------------------------------------------
# Transactions
# ---------------------------------------------------------------------------

TXN_OPTIONS = {
    "read_concern": ReadConcern("snapshot"),  # every read sees one consistent snapshot
    "write_concern": WriteConcern("majority"),  # the commit survives a primary failover
    "read_preference": ReadPreference.PRIMARY,  # transactions read from the primary
}


def transfer_steps(db, session, source: int, target: int, amount: int) -> None:
    """The body of a transfer. The balance check is IN the update's filter, so the debit is
    atomic even without the transaction; the transaction ties the three writes together. An
    update that matches nothing is not an error, so the credit's matched_count is checked too."""
    if amount <= 0:
        raise ValueError("amount must be positive")  # -50 would pass the check and reverse the transfer
    debit = db.wallets.update_one({"_id": source, "balance": {"$gte": amount}}, {"$inc": {"balance": -amount}}, session=session)
    if debit.matched_count == 0:
        raise InsufficientFunds(f"wallet {source} has less than {amount}")
    credit = db.wallets.update_one({"_id": target}, {"$inc": {"balance": amount}}, session=session)
    if credit.matched_count == 0:
        raise UnknownWallet(f"wallet {target} does not exist")
    db.ledger.insert_one({"from": source, "to": target, "amount": amount}, session=session)


def transfer(client, db, source: int, target: int, amount: int) -> str:
    """Move store credit with the callback API. Returns "committed" or why it aborted."""
    with client.start_session() as session:
        try:
            session.with_transaction(lambda s: transfer_steps(db, s, source, target, amount), **TXN_OPTIONS)
        except (InsufficientFunds, UnknownWallet) as err:
            return f"aborted: {err}"
    return "committed"


def manual_abort(client, db) -> dict:
    """start_transaction / abort_transaction by hand: both writes disappear."""
    with client.start_session() as session:
        session.start_transaction(**TXN_OPTIONS)
        db.wallets.update_one({"_id": 1}, {"$inc": {"balance": -100}}, session=session)
        db.wallets.update_one({"_id": 3}, {"$inc": {"balance": 100}}, session=session)
        inside = balances(db, session)
        session.abort_transaction()
    return inside


def isolation_snapshots(client, db) -> list[tuple[str, int]]:
    """What three readers see of wallet 3 while a transaction adds 50 to it."""
    seen = []
    with client.start_session() as session:
        session.start_transaction(**TXN_OPTIONS)
        db.wallets.update_one({"_id": 3}, {"$inc": {"balance": 50}}, session=session)
        seen.append(("inside the transaction", db.wallets.find_one({"_id": 3}, session=session)["balance"]))
        seen.append(("outside, before commit", db.wallets.find_one({"_id": 3})["balance"]))
        session.commit_transaction()
    seen.append(("outside, after commit", db.wallets.find_one({"_id": 3})["balance"]))
    return seen


def write_conflict(client, db) -> dict:
    """Two transactions write the same document. The second does not wait: it fails at once."""
    first, second = client.start_session(), client.start_session()
    try:
        first.start_transaction()
        db.wallets.update_one({"_id": 2}, {"$inc": {"balance": 1}}, session=first)
        second.start_transaction()
        try:
            db.wallets.update_one({"_id": 2}, {"$inc": {"balance": 1}}, session=second)
            return {"error": None}
        except OperationFailure as err:
            return {
                "code": err.code,
                "codeName": err.details.get("codeName"),
                "TransientTransactionError": err.has_error_label("TransientTransactionError"),
            }
        finally:
            second.abort_transaction()
            first.abort_transaction()
    finally:
        first.end_session()
        second.end_session()


def retried_by_with_transaction(client, db) -> int:
    """with_transaction retries the callback after a TransientTransactionError. The first
    attempt is made to collide with another transaction, which then commits; the second
    attempt succeeds. Returns how many times the callback ran."""
    attempts = []
    blocker = client.start_session()

    def callback(session):
        attempts.append(1)
        if len(attempts) == 1:
            blocker.start_transaction()
            db.wallets.update_one({"_id": 1}, {"$inc": {"balance": 10}}, session=blocker)
            try:
                db.wallets.update_one({"_id": 1}, {"$inc": {"balance": 1}}, session=session)  # WriteConflict
            finally:
                blocker.commit_transaction()
        else:
            db.wallets.update_one({"_id": 1}, {"$inc": {"balance": 1}}, session=session)

    with client.start_session() as session:
        session.with_transaction(callback, **TXN_OPTIONS)
    blocker.end_session()
    return len(attempts)


# ---------------------------------------------------------------------------
# Replica set and sharding facts
# ---------------------------------------------------------------------------


def replica_set_summary(client) -> dict:
    """The stable parts of hello (what drivers use to discover the topology) and
    replSetGetStatus (rs.status() in mongosh). Host names, optimes and dates are left out."""
    hello = client.admin.command("hello")
    status = client.admin.command("replSetGetStatus")
    return {
        "setName": hello.get("setName"),
        "isWritablePrimary": hello["isWritablePrimary"],
        "secondary": hello["secondary"],
        "hosts": len(hello.get("hosts", [])),
        "is_mongos": is_mongos(hello),
        "status.myState": status["myState"],  # 1 = PRIMARY, 2 = SECONDARY
        "status.members": [(m["stateStr"], m["health"]) for m in status["members"]],
        "status.majorityVoteCount": status["majorityVoteCount"],
        "status.writeMajorityCount": status["writeMajorityCount"],
    }


def is_mongos(hello: dict) -> bool:
    """A mongos router answers hello with msg "isdbgrid"; a replica set member never does."""
    return hello.get("msg") == "isdbgrid"


def discovery_client_args(client) -> dict:
    """Arguments for a client that discovers the replica set (no directConnection), so read
    preferences can pick members. With directConnection the topology is "Single" and every
    read goes to that one server whatever the read preference says."""
    host, port = client.address
    set_name = client.admin.command("hello")["setName"]
    return {"host": host, "port": port, "replicaset": set_name, "serverSelectionTimeoutMS": 1000}


def read_preference_results(client) -> list[tuple[str, str]]:
    """Which read preferences can be served by a one-member replica set."""
    rs_client = MongoClient(**discovery_client_args(client))
    results = []
    try:
        for name, pref in (
            ("primary", ReadPreference.PRIMARY),
            ("primaryPreferred", ReadPreference.PRIMARY_PREFERRED),
            ("secondaryPreferred", ReadPreference.SECONDARY_PREFERRED),
            ("nearest", ReadPreference.NEAREST),
            ("secondary", ReadPreference.SECONDARY),
        ):
            try:
                rs_client.get_database(DB_NAME, read_preference=pref).wallets.find_one({"_id": 1})
                results.append((name, "served"))
            except ServerSelectionTimeoutError:
                results.append((name, "no member matches"))
    finally:
        rs_client.close()
    return results


def shard_collection_command(namespace: str, key: str, hashed: bool) -> dict:
    """The admin command mongos runs for sh.shardCollection(). Hashed keys spread
    monotonically increasing values (ObjectId, dates) evenly; ranged keys keep neighbours
    together for range queries but send all new inserts to the last chunk."""
    return {"shardCollection": namespace, "key": {key: "hashed" if hashed else 1}}


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    client = db.client
    seed(db)

    p("== with_transaction: transfers ==")
    p("start:", balances(db))
    p("transfer 200 from 1 to 3:", transfer(client, db, 1, 3, 200))
    p("transfer 400 from 2 to 3:", transfer(client, db, 2, 3, 400))
    p("transfer 50 from 1 to 99:", transfer(client, db, 1, 99, 50))
    p("balances:", balances(db), "| ledger entries:", db.ledger.count_documents({}))

    p("\n== start_transaction + abort_transaction ==")
    p("inside before abort:", manual_abort(client, db))
    p("after abort:        ", balances(db))

    p("\n== snapshot isolation ==")
    for who, value in isolation_snapshots(client, db):
        p(f"  wallet 3 seen {who}: {value}")

    p("\n== write conflicts ==")
    p("second writer:", write_conflict(client, db))
    p("with_transaction ran the callback", retried_by_with_transaction(client, db), "times; wallet 1 now", balances(db)[1])

    p("\n== read and write concerns ==")
    defaults = client.admin.command("getDefaultRWConcern")
    p("cluster defaults: read", defaults["defaultReadConcern"], "| write", defaults["defaultWriteConcern"])
    majority = db.get_collection("wallets", read_concern=ReadConcern("majority"), write_concern=WriteConcern(w="majority", j=True))
    p("majority write acknowledged:", majority.update_one({"_id": 3}, {"$set": {"note": "vip"}}).acknowledged)
    p("majority read sees it:", majority.find_one({"_id": 3}, {"_id": 0, "note": 1}))
    try:
        db.get_collection("wallets", write_concern=WriteConcern(w=2, wtimeout=500)).update_one({"_id": 3}, {"$set": {"note": "w2"}})
    except OperationFailure as err:
        p("w=2 on a one-member set ->", type(err).__name__, err.details.get("codeName"))
    # A write concern error is about the ACKNOWLEDGEMENT, not the write: it was applied.
    p("but the write itself was applied:", db.wallets.find_one({"_id": 3}, {"_id": 0, "note": 1}))

    p("\n== replica set ==")
    for key, value in replica_set_summary(client).items():
        p(f"  {key}: {value}")
    p("direct connection topology:", client.topology_description.topology_type_name)
    for name, result in read_preference_results(client):
        p(f"  read preference {name}: {result}")

    p("\n== sharding ==")
    command = shard_collection_command(f"{DB_NAME}.orders", "customer_id", hashed=True)
    p("command for a hashed shard key:", command)
    try:
        client.admin.command(command)
    except OperationFailure as err:
        p("run against a replica set member ->", err.details.get("codeName"), "(only mongos knows sharding commands)")


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
