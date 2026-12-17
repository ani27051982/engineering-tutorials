"""Connecting a Python application to MongoDB with PyMongo: client, safe filters, dataclasses, transactions, pool.

What this lesson teaches
    The same steps as the SQL connect lessons, translated to MongoDB:
    1. the connection string from an environment variable, one ``MongoClient`` closed with ``with``;
    2. building filters from user input safely (MongoDB's version of SQL injection is operator
       injection: a dict where you expected a string);
    3. documents into a dataclass, with money stored as Decimal128 instead of float;
    4. a multi-document transaction with ``session.with_transaction`` (needs a replica set);
    5. error handling: a unique index violation is ``DuplicateKeyError`` with code 11000;
    6. the connection pool that every MongoClient already has (``maxPoolSize`` and friends).

The data
    One ``books`` collection in the database ``t_connect_python``, dropped and refilled on every run.

Gotchas worth remembering
    - ``MongoClient(...)`` does not connect: it starts background monitoring and returns at once.
      A wrong host shows up on the first operation (after ``serverSelectionTimeoutMS``), so call
      ``ping`` at startup if you want to fail fast.
    - Create ONE client per process and share it: it is thread-safe and owns the pool. A client per
      request opens and tears down connections every time. After ``fork()`` create a new one.
    - A filter value taken from JSON input can be a dict such as ``{"$ne": null}``; dropped into a
      filter it becomes an operator and matches everything. Check the type, or wrap it in ``$eq``.
    - Floats cannot hold 39.99 exactly. Store money as Decimal128 and convert at the edges.
    - Transactions need a replica set or a sharded cluster (docker-compose runs a one-node
      replica set). ``with_transaction`` retries on TransientTransactionError for you.

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python connect/python/mongodb/mongodb.py
    MONGODB_URL="mongodb://host:27017/?replicaSet=rs0" python connect/python/mongodb/mongodb.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import re
import sys
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass
from decimal import Decimal
from typing import Any

from bson.decimal128 import Decimal128
from pymongo import ASCENDING, MongoClient
from pymongo.collection import Collection
from pymongo.errors import BulkWriteError, DuplicateKeyError, PyMongoError

DB_NAME = "t_connect_python"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"
DUPLICATE_KEY = 11000


# ---------------------------------------------------------------------------
# 1. Settings and the client
# ---------------------------------------------------------------------------


def url(env: dict[str, str] | None = None) -> str:
    """The connection string from MONGODB_URL, with the docker-compose value as the default."""
    env = os.environ if env is None else env
    return env.get("MONGODB_URL", DEFAULT_URL)


def safe_url(u: str) -> str:
    """The URL for log lines, with any password masked (never log a real password)."""
    return re.sub(r"//([^:/@]+):[^@]*@", r"//\1:***@", u)


def connect(**options: Any) -> MongoClient:
    """One client for the whole program. ``with connect() as client:`` closes its pool at the end."""
    return MongoClient(url(), appname="t_connect_python", serverSelectionTimeoutMS=5000, **options)


def reset(client: MongoClient) -> Collection:
    """Drop the lesson's database and create ``books`` with a unique index on isbn."""
    client.drop_database(DB_NAME)
    books = client[DB_NAME]["books"]
    books.create_index([("isbn", ASCENDING)], unique=True, name="books_isbn_key")
    return books


# ---------------------------------------------------------------------------
# 2. Safe filters and 3. documents into dataclasses
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Book:
    isbn: str
    title: str
    author: str
    year: int
    price: Decimal


BOOKS = [
    Book("9780134685991", "Effective Java", "Joshua Bloch", 2018, Decimal("45.00")),
    Book("9781449373320", "Designing Data-Intensive Applications", "Martin Kleppmann", 2017, Decimal("39.99")),
    Book("9780321842688", "Hacker's Delight", "Henry S. Warren", 2012, Decimal("49.99")),
    Book("9781492056355", "Fluent Python", "Luciano Ramalho", 2022, Decimal("59.99")),
]
# What an attacker sends as the "title" field of a JSON request body.
INJECTION: Any = {"$ne": None}


def to_document(book: Book) -> dict[str, Any]:
    """Dataclass to BSON-ready dict. Decimal is not a BSON type: Decimal128 is."""
    doc = asdict(book)
    doc["price"] = Decimal128(book.price)
    return doc


def from_document(doc: dict[str, Any]) -> Book:
    """BSON document to dataclass. ``_id`` is left out by the projections below."""
    return Book(doc["isbn"], doc["title"], doc["author"], doc["year"], doc["price"].to_decimal())


def add_book(books: Collection, book: Book, session=None) -> None:
    books.insert_one(to_document(book), session=session)


def add_books(books: Collection, items: list[Book]) -> int:
    """insert_many sends the documents in batches, one round trip per batch."""
    return len(books.insert_many([to_document(b) for b in items]).inserted_ids)


def find_by_title_unsafe(books: Collection, title: Any) -> int:
    """DO NOT DO THIS with untrusted input: a dict value turns into query operators."""
    return books.count_documents({"title": title})


def find_by_title(books: Collection, title: Any) -> list[Book]:
    """Safe: reject anything that is not a string, and use $eq so the value can only be compared."""
    if not isinstance(title, str):
        raise TypeError(f"title must be a string, got {type(title).__name__}")
    return [from_document(d) for d in books.find({"title": {"$eq": title}}, {"_id": 0}).sort("isbn", ASCENDING)]


def books_by_author(books: Collection, author_prefix: str) -> list[Book]:
    """re.escape: user text in a $regex is code too ('.*' would match everything)."""
    pattern = "^" + re.escape(author_prefix)
    cursor = books.find({"author": {"$regex": pattern}}, {"_id": 0}).sort([("year", ASCENDING), ("isbn", ASCENDING)])
    return [from_document(d) for d in cursor]


# ---------------------------------------------------------------------------
# 4. Transactions and 5. error handling
# ---------------------------------------------------------------------------


def add_books_atomically(client: MongoClient, books: Collection, items: list[Book]) -> None:
    """All or nothing across several documents. Every operation must pass ``session=``."""
    def work(session):
        for book in items:
            add_book(books, book, session=session)

    with client.start_session() as session:
        session.with_transaction(work)  # commits, or aborts and re-raises


def is_unique_violation(exc: BaseException) -> bool:
    """Error code 11000 (E11000 duplicate key). insert_many reports it per document instead."""
    if isinstance(exc, DuplicateKeyError):
        return exc.code == DUPLICATE_KEY
    if isinstance(exc, BulkWriteError):
        return any(e["code"] == DUPLICATE_KEY for e in exc.details["writeErrors"])
    return False


# ---------------------------------------------------------------------------
# 6. The connection pool
# ---------------------------------------------------------------------------


def pooled_client(max_pool_size: int = 2) -> MongoClient:
    """Every MongoClient has one pool per server. These options size it."""
    return connect(
        maxPoolSize=max_pool_size,  # at most this many sockets per server (default 100)
        minPoolSize=0,              # sockets kept open even when idle
        maxIdleTimeMS=60_000,       # close sockets idle longer than this
        waitQueueTimeoutMS=2_000,   # how long an operation waits for a free socket
    )


def concurrent_reads(client: MongoClient, threads: int) -> int:
    """Many threads, one client: operations queue for the pooled sockets instead of opening new ones."""
    books = client[DB_NAME]["books"]
    with ThreadPoolExecutor(max_workers=threads) as executor:
        counts = list(executor.map(lambda _: books.count_documents({}), range(threads)))
    return len(counts)


# ---------------------------------------------------------------------------
# The walkthrough
# ---------------------------------------------------------------------------


def describe(book: Book) -> str:
    return f"{book.title} by {book.author} ({book.year}) {book.price}"


def demo(out) -> None:
    """Walk through the lesson. Deterministic: the database is dropped first, no ObjectIds printed."""
    print("== 1. connect and close", file=out)
    with connect() as client:  # closes the client and its pool at the end of the block
        print(f"  ping: {client.admin.command('ping')['ok']}", file=out)
        print(f"  server major version: {client.server_info()['version'].split('.')[0]}", file=out)
        hello = client.admin.command("hello")
        print(f"  replica set: {hello.get('setName')} (transactions need one)", file=out)
        books = reset(client)

        print("== 2. filters from user input", file=out)
        add_book(books, BOOKS[0])
        print(f"  insert_many inserted {add_books(books, BOOKS[1:])} more", file=out)
        print(f"  title with a quote, as a value: {len(find_by_title(books, BOOKS[2].title))} document", file=out)
        print(f"  untrusted dict as the filter value: {{'title': {INJECTION!r}}}", file=out)
        print(f"    -> {find_by_title_unsafe(books, INJECTION)} documents: every book leaked (operator injection)", file=out)
        try:
            find_by_title(books, INJECTION)
        except TypeError as exc:
            print(f"  checked and wrapped in $eq: rejected ({exc})", file=out)
        print(f"  regex from user text is escaped: {len(books_by_author(books, '.*'))} matches for '.*'", file=out)

        print("== 3. documents into dataclasses", file=out)
        for book in books_by_author(books, ""):
            print(f"  {describe(book)}", file=out)
        print(f"  {books_by_author(books, 'Martin')[0]!r}", file=out)
        stored = books.find_one({"isbn": BOOKS[1].isbn}, {"_id": 0, "price": 1})["price"]
        print(f"  price is stored as {type(stored).__name__}: {stored}", file=out)

        print("== 4. transactions", file=out)
        try:
            add_books_atomically(client, books, [
                Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
                BOOKS[1],  # duplicate isbn: the whole batch must disappear
            ])
        except DuplicateKeyError:
            print(f"  batch with a duplicate aborted: still {books.count_documents({})} books", file=out)
        add_books_atomically(client, books, [
            Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
            Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, Decimal("37.49")),
        ])
        print(f"  clean batch committed: now {books.count_documents({})} books", file=out)

        print("== 5. error handling", file=out)
        try:
            add_book(books, BOOKS[0])
        except PyMongoError as exc:
            print(f"  {type(exc).__name__}: code {exc.code}, index {exc.details['keyPattern']}", file=out)
            print(f"  is_unique_violation: {is_unique_violation(exc)}", file=out)
        try:
            books.insert_many([to_document(BOOKS[2]), to_document(BOOKS[3])], ordered=False)
        except BulkWriteError as exc:
            codes = sorted(e["code"] for e in exc.details["writeErrors"])
            print(f"  insert_many(ordered=False): BulkWriteError, codes {codes}, "
                  f"is_unique_violation: {is_unique_violation(exc)}", file=out)

    print("== 6. connection pool", file=out)
    with pooled_client(max_pool_size=2) as client:
        print(f"  maxPoolSize: {client.options.pool_options.max_pool_size}", file=out)
        print(f"  20 threads, one client: {concurrent_reads(client, 20)} reads answered", file=out)


def main() -> None:
    print(f"connecting to {safe_url(url())}")
    demo(sys.stdout)


if __name__ == "__main__":
    main()
