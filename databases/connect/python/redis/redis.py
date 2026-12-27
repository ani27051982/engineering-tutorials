"""Connecting a Python application to Redis with redis-py: client, safe arguments, dataclasses, MULTI/EXEC, pool.

What this lesson teaches
    The same steps as the SQL connect lessons, translated to Redis:
    1. the URL from an environment variable, a client closed with ``with``;
    2. why Redis commands need no escaping (arguments are length-prefixed), and where injection
       still exists: Lua script text. Pass input through KEYS and ARGV instead;
    3. hashes into a dataclass: everything comes back as a string, so convert types yourself;
    4. transactions: MULTI/EXEC (all queued commands run together, but there is NO rollback) and
       WATCH for optimistic check-and-set;
    5. "unique violation": Redis has no constraints. Enforce uniqueness atomically (a Lua script
       that checks and writes), and recognise server errors (``ResponseError``, e.g. WRONGTYPE);
    6. connection pools: ``ConnectionPool`` (fails fast when full) and ``BlockingConnectionPool``
       (waits up to a timeout).

The data
    Book hashes under the key prefix ``t_connect_python:``, plus a sorted set indexing them by year.
    Only keys with that prefix are deleted (SCAN, never FLUSHALL: the server is shared).

Gotchas worth remembering
    - ``decode_responses=True`` gives ``str`` instead of ``bytes``; without it every value is bytes.
    - A ``Redis`` object already owns a pool. Create one per process and share it; building a
      client per request wastes connections.
    - Inside MULTI/EXEC a failing command does not undo the others. Validate before you queue.
    - This file is named redis.py like the package it uses, so it removes its own folder from
      ``sys.path`` before ``import redis`` (otherwise Python would import this file instead).
      In your own code, simply never name a module after a package you import.

Run it (from databases/, Redis running, see docker-compose.yml)
    python connect/python/redis/redis.py
    REDIS_URL=redis://:secret@host:6379/0 python connect/python/redis/redis.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import re
import sys
from dataclasses import dataclass
from decimal import Decimal

_HERE = os.path.dirname(os.path.abspath(__file__))
sys.path[:] = [p for p in sys.path if os.path.abspath(p or os.curdir) != _HERE]

import redis  # noqa: E402  (must come after the sys.path fix above)
from redis.exceptions import ConnectionError as RedisConnectionError  # noqa: E402
from redis.exceptions import ResponseError, WatchError  # noqa: E402

PREFIX = "t_connect_python:"
DEFAULT_URL = "redis://localhost:6379/0"


# ---------------------------------------------------------------------------
# 1. Settings and the client
# ---------------------------------------------------------------------------


def url(env: dict[str, str] | None = None) -> str:
    """The URL from REDIS_URL, with the docker-compose value as the default."""
    env = os.environ if env is None else env
    return env.get("REDIS_URL", DEFAULT_URL)


def safe_url(u: str) -> str:
    """The URL for log lines, with any password masked (never log a real password)."""
    return re.sub(r"//([^:/@]*):[^@]*@", r"//\1:***@", u)


def connect(**options) -> redis.Redis:
    """A client with its own pool. ``with connect() as r:`` closes the pool's connections at the end."""
    return redis.Redis.from_url(url(), decode_responses=True, socket_timeout=5, **options)


def key(*parts: object) -> str:
    """Every key of this lesson starts with PREFIX: one namespace, easy to find and delete."""
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    """Delete only this lesson's keys. SCAN walks the keyspace in steps; KEYS would block the server."""
    doomed = list(r.scan_iter(match=PREFIX + "*", count=500))
    return r.delete(*doomed) if doomed else 0


# ---------------------------------------------------------------------------
# 2. Arguments, not text, and 3. hashes into dataclasses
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
# Text that would break a hand-built protocol line or a script: quotes, a newline, a fake command.
NASTY = "x' OR '1'='1\r\n*1\r\n$8\r\nFLUSHALL\r\n"

# Atomic "insert if absent": the check and the writes run as one step on the server.
# Input arrives ONLY through KEYS and ARGV; the script text never changes, so it is cached once.
ADD_UNIQUE = """
if redis.call('EXISTS', KEYS[1]) == 1 then
  return 0
end
redis.call('HSET', KEYS[1], 'isbn', ARGV[1], 'title', ARGV[2], 'author', ARGV[3], 'year', ARGV[4], 'price', ARGV[5])
redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
return 1
"""


class DuplicateBook(Exception):
    """Our own "unique violation": Redis has no constraints, the script reports it."""


def to_hash(book: Book) -> dict[str, str]:
    return {"isbn": book.isbn, "title": book.title, "author": book.author,
            "year": str(book.year), "price": str(book.price)}


def from_hash(h: dict[str, str]) -> Book:
    """Every field comes back as a string: the types live in your code, not in Redis."""
    return Book(h["isbn"], h["title"], h["author"], int(h["year"]), Decimal(h["price"]))


def add_book(r: redis.Redis, book: Book) -> None:
    """Hash plus index entry, atomically. Raises DuplicateBook when the isbn exists."""
    script = r.register_script(ADD_UNIQUE)  # EVALSHA; loads the script first if it is not cached
    h = to_hash(book)
    added = script(keys=[key("book", book.isbn), key("books", "by_year")],
                   args=[h["isbn"], h["title"], h["author"], h["year"], h["price"]])
    if added == 0:
        raise DuplicateBook(book.isbn)


def unsafe_script(title: str) -> str:
    """DO NOT DO THIS: user text pasted into Lua becomes code (and a new cached script each time)."""
    return f"return redis.call('HSET', KEYS[1], 'note', '{title}')"


def round_trip(r: redis.Redis, value: str) -> bool:
    """Any bytes survive as an argument: RESP sends the length first, so nothing is parsed."""
    r.set(key("note"), value)
    return r.get(key("note")) == value


def get_book(r: redis.Redis, isbn: str) -> Book | None:
    h = r.hgetall(key("book", isbn))
    return from_hash(h) if h else None  # a missing key is an empty dict, not an error


def books_by_year(r: redis.Redis) -> list[Book]:
    """Read the index, then fetch every hash in ONE round trip with a (non-transactional) pipeline."""
    isbns = r.zrange(key("books", "by_year"), 0, -1)  # score order; ties ordered by member
    pipe = r.pipeline(transaction=False)
    for isbn in isbns:
        pipe.hgetall(key("book", isbn))
    return [from_hash(h) for h in pipe.execute()]


def count_books(r: redis.Redis) -> int:
    return r.zcard(key("books", "by_year"))


# ---------------------------------------------------------------------------
# 4. Transactions
# ---------------------------------------------------------------------------


def add_books_multi(r: redis.Redis, books: list[Book]) -> list:
    """MULTI/EXEC: the commands are queued and run back to back; no other client runs in between."""
    pipe = r.pipeline(transaction=True)
    for book in books:
        pipe.hset(key("book", book.isbn), mapping=to_hash(book))
        pipe.zadd(key("books", "by_year"), {book.isbn: book.year})
    return pipe.execute()


def no_rollback(r: redis.Redis) -> tuple[str, str]:
    """One command fails at EXEC time; the one before it has already been applied."""
    k = key("book", BOOKS[0].isbn)
    pipe = r.pipeline(transaction=True)
    pipe.hset(k, "price", "44.00")
    pipe.hincrby(k, "title", 1)  # title is not an integer: this command fails
    try:
        pipe.execute()
        error = "no error"
    except ResponseError as exc:
        # redis-py wraps the server's reply: "Command # 2 (...) of pipeline caused error: <reply>"
        error = str(exc).rsplit("caused error: ", 1)[-1]
    return error, r.hget(k, "price")


def raise_price(r: redis.Redis, isbn: str, by: Decimal) -> Decimal:
    """Optimistic locking: WATCH the key, read, then MULTI/EXEC; retried if someone else wrote first."""
    k = key("book", isbn)

    def update(pipe: redis.client.Pipeline) -> None:
        current = Decimal(pipe.hget(k, "price"))  # immediate mode: runs now, after WATCH
        pipe.multi()
        pipe.hset(k, "price", str(current + by))

    r.transaction(update, k)
    return Decimal(r.hget(k, "price"))


def watch_conflict(r: redis.Redis, isbn: str) -> str:
    """A second client changes the watched key before EXEC: the transaction is not applied."""
    k = key("book", isbn)
    with r.pipeline() as pipe:
        pipe.watch(k)
        pipe.hget(k, "price")
        r.hset(k, "price", "1.00")  # someone else writes in between
        pipe.multi()
        pipe.hset(k, "price", "99.00")
        try:
            pipe.execute()
            return "applied"
        except WatchError:
            return f"WatchError, price stays {r.hget(k, 'price')}"


# ---------------------------------------------------------------------------
# 6. Connection pools
# ---------------------------------------------------------------------------


def exhaust(pool: redis.ConnectionPool, size: int) -> str:
    """Hold every connection, then ask for one more."""
    held = [pool.get_connection() for _ in range(size)]
    try:
        pool.get_connection()
        return "got a connection (unexpected)"
    except RedisConnectionError as exc:
        return f"{type(exc).__name__}: {exc}"
    finally:
        for conn in held:
            pool.release(conn)


# ---------------------------------------------------------------------------
# The walkthrough
# ---------------------------------------------------------------------------


def describe(book: Book) -> str:
    return f"{book.title} by {book.author} ({book.year}) {book.price}"


def demo(out) -> None:
    """Walk through the lesson. Deterministic: only our keys are deleted first, output is sorted."""
    print("== 1. connect and close", file=out)
    with connect() as r:  # the client's connections are closed at the end of the block
        print(f"  ping: {r.ping()}", file=out)
        print(f"  server major version: {r.info('server')['redis_version'].split('.')[0]}", file=out)
        reset(r)

        print("== 2. arguments, not text", file=out)
        for book in BOOKS:
            add_book(r, book)
        print(f"  added {count_books(r)} books with one cached Lua script (KEYS and ARGV)", file=out)
        print(f"  quotes, CRLF and a fake FLUSHALL survive as a plain value: {round_trip(r, NASTY)}", file=out)
        print(f"  Lua built from text: {unsafe_script(BOOKS[2].title)}", file=out)
        try:
            r.eval(unsafe_script(BOOKS[2].title), 1, key("note:lua"))
        except ResponseError as exc:
            print(f"    -> the quote in Hacker's breaks the script: {str(exc).split(':', 1)[0]}", file=out)

        print("== 3. hashes into dataclasses", file=out)
        for book in books_by_year(r):
            print(f"  {describe(book)}", file=out)
        print(f"  {get_book(r, BOOKS[1].isbn)!r}", file=out)
        print(f"  raw field types: {sorted({type(v).__name__ for v in r.hgetall(key('book', BOOKS[1].isbn)).values()})}", file=out)
        print(f"  missing key: {get_book(r, 'nope')}", file=out)

        print("== 4. transactions", file=out)
        replies = add_books_multi(r, [
            Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
            Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, Decimal("37.49")),
        ])
        print(f"  MULTI/EXEC replies {replies}: now {count_books(r)} books", file=out)
        error, price = no_rollback(r)
        print(f"  EXEC with a failing command: {error}; the HSET before it stayed: price {price}", file=out)
        print(f"  WATCH + MULTI raised a price to {raise_price(r, BOOKS[3].isbn, Decimal('5.00'))}", file=out)
        print(f"  concurrent write between WATCH and EXEC: {watch_conflict(r, BOOKS[2].isbn)}", file=out)

        print("== 5. error handling", file=out)
        try:
            add_book(r, BOOKS[0])
        except DuplicateBook as exc:
            print(f"  duplicate isbn {exc} refused by the script: DuplicateBook", file=out)
        try:
            r.lpush(key("book", BOOKS[0].isbn), "oops")  # a list command on a hash
        except ResponseError as exc:
            print(f"  {type(exc).__name__}: {str(exc).split(' ', 1)[0]}", file=out)

    print("== 6. connection pools", file=out)
    pool = redis.ConnectionPool.from_url(url(), max_connections=2, decode_responses=True)
    shared = redis.Redis(connection_pool=pool)
    print(f"  10 commands through a pool of 2: {sum(1 for _ in range(10) if shared.ping())} answered", file=out)
    print(f"  ConnectionPool, all 2 in use: {exhaust(pool, 2)}", file=out)
    pool.disconnect()
    blocking = redis.BlockingConnectionPool.from_url(url(), max_connections=2, timeout=0.2)
    print(f"  BlockingConnectionPool waits 0.2 s, then: {exhaust(blocking, 2)}", file=out)
    blocking.disconnect()


def main() -> None:
    print(f"connecting to {safe_url(url())}")
    demo(sys.stdout)


if __name__ == "__main__":
    main()
