"""What every store answers, in exactly the same shape.

The four stores (:mod:`.sql`, :mod:`.document`, :mod:`.wide`, :mod:`.graph`)
implement the same seven access patterns and return the same dictionaries,
so a test can ask all four the same question and compare the answers, and
the comparison tables differ only in the :class:`~sqlnosql.cost.Cost`.

Access patterns (the "API" a data model is designed around):

1. ``order_history(user_id)``: a user's newest orders with their lines and product names.
2. ``product_page(product_id)``: the product, its rating and its newest reviews.
3. ``top_sellers(category)``: products of a category by units sold.
4. ``place_order(...)``: the cross-entity transaction (stock, order, lines, idempotency).
5. ``add_review(...)``: a review and the product's rating.
6. ``also_bought(product_id)``: customers who bought X also bought Y.
7. ``revenue_report()``: revenue and units by category and month (an ad-hoc report).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
from typing import Protocol

from sqlnosql.cost import Cost, IdempotencyKeyReused
from sqlnosql.domain import DAY_MS, MONTH_DAYS, Dataset

#: Orders shown on the order history page.
HISTORY_LIMIT = 5
#: Reviews shown on the product page.
PAGE_REVIEWS = 5
#: Products in a top-sellers list and in an also-bought list.
TOP_N = 5

MONTH_MS = MONTH_DAYS * DAY_MS

OPS = ("order_history", "product_page", "top_sellers", "place_order", "add_review", "also_bought",
       "revenue_report")


class Store(Protocol):
    """The interface all four models implement."""

    name: str

    def load(self, ds: Dataset) -> None:
        """Bulk-load the dataset (not counted in any cost)."""

    def order_history(self, user_id: str, limit: int = HISTORY_LIMIT) -> tuple[list[dict], Cost]:
        """Newest orders first: ``[{"order_id","day","total_cents","lines":[...]}]``."""

    def product_page(self, product_id: str, reviews: int = PAGE_REVIEWS) -> tuple[dict, Cost]:
        """``{"product_id","name","category","price_cents","stock","rating_avg","review_count","reviews"}``."""

    def top_sellers(self, category: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """``[{"product_id","name","units"}]`` by units sold, ties by product id."""

    def place_order(self, user_id: str, items: list[tuple[str, int]], order_id: str, now_ms: int,
                    idempotency_key: str | None = None) -> tuple[dict, Cost]:
        """All or nothing: ``{"order_id","total_cents","duplicate"}`` or :class:`OutOfStock`.

        An idempotency key belongs to one user and one order: the same user sending
        it again with other items gets :class:`IdempotencyKeyReused`.
        """

    def add_review(self, review_id: str, user_id: str, product_id: str, rating: int,
                   now_ms: int) -> tuple[dict, Cost]:
        """``{"review_id","product_id","rating_avg","review_count"}``."""

    def also_bought(self, product_id: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """``[{"product_id","name","buyers"}]``: distinct co-buyers, ties by product id."""

    def revenue_report(self) -> tuple[list[dict], Cost]:
        """``[{"category","month","revenue_cents","units"}]`` sorted by category and month."""


def rating_avg(total: int, count: int) -> float | None:
    """Average rating rounded to two decimals, ``None`` without reviews."""
    return round(total / count, 2) if count else None


def month_of(created_ms: int) -> int:
    """Reporting month (0, 1, 2 ...) of a timestamp."""
    return created_ms // MONTH_MS


def line_view(product_id: str, name: str, qty: int, unit_price_cents: int) -> dict:
    """One order line as every store returns it."""
    return {"product_id": product_id, "name": name, "qty": qty, "unit_price_cents": unit_price_cents}


def order_view(order_id: str, created_ms: int, total_cents: int, lines: list[dict]) -> dict:
    """One order as every store returns it."""
    return {"order_id": order_id, "day": created_ms // DAY_MS, "total_cents": total_cents, "lines": lines}


def review_view(review_id: str, user_id: str, rating: int, created_ms: int) -> dict:
    """One review on the product page."""
    return {"review_id": review_id, "user_id": user_id, "rating": rating, "day": created_ms // DAY_MS}


def top(counts: dict[str, int], names: dict[str, str], n: int, field: str) -> list[dict]:
    """The ``n`` largest counts, ties broken by product id (the order every store uses)."""
    ranked = sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))[:n]
    return [{"product_id": pid, "name": names[pid], field: c} for pid, c in ranked]


def request_hash(items: list[tuple[str, int]]) -> str:
    """Fingerprint of the ordered items, stored beside the idempotency key (line order does not matter)."""
    text = ",".join(f"{pid}:{qty}" for pid, qty in sorted(items))
    return hashlib.blake2b(text.encode(), digest_size=16).hexdigest()


def first_order(order_id: str, total_cents: int, stored_hash: str, items: list[tuple[str, int]]) -> dict:
    """The answer to a retry: the first order, or an error when the key came with other items.

    Without the comparison a client that reuses a key by mistake is told "placed"
    for an order that was never placed.
    """
    if stored_hash != request_hash(items):
        raise IdempotencyKeyReused(f"the key was already used for order {order_id} with other items")
    return {"order_id": order_id, "total_cents": total_cents, "duplicate": True}


def check_items(items: list[tuple[str, int]]) -> list[tuple[str, int]]:
    """Validate order items: 1 to 20 lines, distinct products, quantities 1 to 100."""
    if not 1 <= len(items) <= 20:
        raise ValueError("an order has 1 to 20 lines")
    if len({p for p, _ in items}) != len(items):
        raise ValueError("each product at most once per order")
    for _, qty in items:
        if not isinstance(qty, int) or not 1 <= qty <= 100:
            raise ValueError("quantities are 1 to 100")
    return list(items)
