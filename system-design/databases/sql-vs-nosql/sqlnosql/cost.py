"""What one operation cost: round trips, items read and written, and where.

Every store method returns its answer together with a :class:`Cost`. The cost
is not estimated from the query text: the store counts what its own code
actually touched (rows, documents, items, edges) as it runs, and tags each
count with a *routing key* (the value a sharded deployment would partition
that item by). The simulation then routes those counts to 1, 4 or 16 nodes.

The latency model turns the counts into milliseconds with four constants. They
are deliberately simple and the same for every model, so that differences in
the tables come from what each data model makes the code touch, not from
tuning:

* ``RTT_MS``: one network round trip between the application and a database node;
* ``REQUEST_MS``: fixed work per request on a node (parse, plan, look up the partition);
* ``READ_MS``: reading one row, item, document or edge from an index in memory;
* ``WRITE_MS``: writing one (log append plus index maintenance), doubled for
  distributed transactional writes (prepare and commit), as DynamoDB bills a
  transactional write as two write units.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field

RTT_MS = 0.5
REQUEST_MS = 0.05
READ_MS = 0.02
WRITE_MS = 0.10
TXN_FACTOR = 2.0


@dataclass
class Cost:
    """Counts for one logical operation (one page, one order, one report)."""

    model: str
    op: str
    round_trips: int = 0  # requests sent to the database (load)
    serial: int = 0  # requests that had to wait for the previous one (latency)
    reads: int = 0
    writes: int = 0
    txn: bool = False  # writes were part of a distributed-style transaction
    scatter: bool = False  # the query had no partition key: every node must answer
    touched: dict[str, list[int]] = field(default_factory=dict)  # routing key -> [reads, writes]

    def trip(self, n: int = 1, parallel: bool = False) -> None:
        """Record ``n`` requests; ``parallel`` ones are sent together and wait once."""
        self.round_trips += n
        self.serial += 1 if parallel else n

    def read(self, key: str, n: int = 1) -> None:
        """Record ``n`` items read that live under routing key ``key``."""
        if n:
            self.reads += n
            self.touched.setdefault(key, [0, 0])[0] += n

    def write(self, key: str, n: int = 1) -> None:
        """Record ``n`` items written under routing key ``key``."""
        if n:
            self.writes += n
            self.touched.setdefault(key, [0, 0])[1] += n

    def node_work_ms(self) -> float:
        """Work on a single node that holds everything."""
        return (self.round_trips * REQUEST_MS + self.reads * READ_MS
                + self.writes * WRITE_MS * (TXN_FACTOR if self.txn else 1.0))

    def latency_ms(self) -> float:
        """Modelled latency on one idle node: the waits plus the node's work."""
        return round(self.serial * RTT_MS + self.node_work_ms(), 3)

    def write_units(self) -> dict[str, float]:
        """Write units per routing key, as DynamoDB counts them against a partition's limit.

        A transactional write takes two units (prepare and commit). The entry of an
        index is counted the same way here: a changed index key really is two writes
        (delete the old entry, put the new one).
        """
        factor = TXN_FACTOR if self.txn else 1.0
        return {k: w * factor for k, (_, w) in self.touched.items() if w}

    def view(self) -> dict:
        """The numbers the API, the examples and the tables show."""
        return {"round_trips": self.round_trips, "reads": self.reads, "writes": self.writes,
                "two_phase_write": self.txn, "scatter": self.scatter, "model_latency_ms": self.latency_ms()}


class StoreError(Exception):
    """Base class of the errors a store raises on purpose."""

    code = "store_error"


class OutOfStock(StoreError):
    """A line asked for more than the product has; nothing was written."""

    code = "out_of_stock"

    def __init__(self, product_id: str) -> None:
        """Remember which product ran out."""
        super().__init__(f"not enough stock for {product_id}")
        self.product_id = product_id


class NotFound(StoreError):
    """A user or product does not exist."""

    code = "not_found"


class IdempotencyKeyReused(StoreError):
    """The user already sent this idempotency key with another order; nothing was written."""

    code = "idempotency_key_reused"


class ConditionFailed(StoreError):
    """A conditional write found the item in another state (compare-and-set lost)."""

    code = "condition_failed"


class DocumentTooLarge(StoreError):
    """A document (or item) would exceed the store's size limit."""

    code = "document_too_large"


class InjectedCrash(StoreError):
    """The failure injector stopped the operation half way, as a process crash would."""

    code = "crash"


class FailureInjector:
    """Crash an operation after a given number of writes (``None`` = never).

    Stores call :meth:`tick` after each write they make, so a test can stop
    ``place_order`` between the stock update and the order insert and look at
    what each model left behind.
    """

    def __init__(self) -> None:
        """No failure armed."""
        self.crash_after: int | None = None
        self.writes = 0

    def arm(self, after_writes: int) -> None:
        """Crash at the ``after_writes``-th write from now."""
        self.crash_after, self.writes = after_writes, 0

    def disarm(self) -> None:
        """Stop injecting."""
        self.crash_after = None

    def tick(self) -> None:
        """Count one write; raise :class:`InjectedCrash` when the armed count is reached."""
        if self.crash_after is None:
            return
        self.writes += 1
        if self.writes >= self.crash_after:
            self.crash_after = None
            raise InjectedCrash(f"crashed after {self.writes} writes")
