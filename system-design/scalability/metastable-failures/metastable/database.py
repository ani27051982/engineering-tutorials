"""The database of the price service: rows with versions, and a hard limit of queries at a time.

A query reads its row when it *begins* and answers when it ends. A write in between is not in the answer,
which is why every row carries a version.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass

from metastable.loop import Loop
from metastable.settings import Settings
from metastable.station import NEVER, Job, Rules, Station


@dataclass(frozen=True)
class Row:
    """What the shop needs to know about one product."""

    product: str
    price_cents: int
    stock: int
    version: int


def product_name(number: int) -> str:
    """``p-007`` for 7. Number 0 is the most popular product."""
    return f"p-{number:03d}"


def first_rows(count: int) -> dict[str, Row]:
    """The catalogue at the start. The price follows from the number, so a test can tell a wrong one."""
    return {product_name(n): Row(product_name(n), 1_000 + 7 * n, 20 + n % 50, 1) for n in range(count)}


class Database:
    """Rows, and a :class:`~metastable.station.Station` with one worker for each query that may run."""

    def __init__(self, loop: Loop, settings: Settings) -> None:
        """A full catalogue. Waiting queries wait in the connection pool of the price service."""
        self.cost = settings.query_cost
        self.rows = first_rows(settings.products)
        cap = settings.queue_cap * settings.db_limit / settings.query_cost
        self.station = Station(loop, "database", settings.db_limit, Rules(
            cap=cap, newest_first=settings.newest_first, drop_expired=settings.drop_expired or settings.pass_deadline))
        self.up = True

    def query(self, product: str, done: Callable[[Row | None], None], lost: Callable[[], None],
              deadline: float = NEVER) -> bool:
        """Read one row. ``done(None)`` means that there is no such product. False if the line is full."""
        if not self.up:
            return False
        row: list[Row | None] = [None]

        def begins() -> None:
            row[0] = self.rows.get(product)

        return self.station.submit(Job(self.cost, lambda job: done(row[0]), lambda job: lost(), deadline, begins))

    def write(self, product: str, price_cents: int) -> Row:
        """A new price. The next version of the row, at once: writes are not what this lesson is about."""
        old = self.rows[product]
        self.rows[product] = Row(product, price_cents, old.stock, old.version + 1)
        return self.rows[product]

    def die(self) -> None:
        """Every query is lost, those who asked are told, and new ones are refused until :meth:`come_back`."""
        self.up = False
        self.station.kill()

    def come_back(self) -> None:
        """The rows are still there: they were on disk."""
        self.up = True
