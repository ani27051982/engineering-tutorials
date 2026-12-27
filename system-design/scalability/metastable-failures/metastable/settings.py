"""Every number and every switch of the shop in one place, and the three versions of it.

``USUAL`` is the shop as it is usually built: each part is sensible on its own. ``FIXED`` adds what most
teams add after their first outage. ``FULL`` has every fix of this lesson. The fixes are switches, so that
example 7 can turn on one at a time.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, replace

from metastable.station import NEVER

ALWAYS = 1e9  #: a time to live with which every price is always in the cache


@dataclass(frozen=True)
class Settings:
    """Times are in seconds, rates per second."""

    # What the parts can do. One page needs one price; a price that is not in the cache needs one query.
    shop_workers: int = 4
    shop_cost: float = 0.004
    price_workers: int = 4
    price_cost: float = 0.040  #: 4 / 0.040 = 100 prices a second
    db_limit: int = 5  #: queries at a time, the hard limit of the database
    query_cost: float = 0.200  #: 5 / 0.200 = 25 queries a second
    products: int = 500
    ttl: float = 30.0  #: how long the cache trusts a price

    # How long everybody is willing to wait.
    page_deadline: float = 3.0  #: the customer, enforced by the gateway
    attempt_timeout: float = 1.0  #: the shop, for one call to the price service
    fetch_timeout: float = 0.8  #: the price service, for one query

    # The shop's retry client.
    attempts: int = 3
    backoff: float = 0.0  #: longest pause before the second attempt; doubles each time
    backoff_cap: float = 1.0
    retry_budget: float | None = None  #: retries allowed for each first attempt, for example 0.1
    retry_budget_most: float = 10.0  #: and at most so many saved up
    breaker: bool = False
    breaker_share: float = 0.5  #: opens when this share of the last calls has failed
    breaker_window: int = 20
    breaker_pause: float = 5.0  #: how long it stays open before one call may look again

    # Waiting lines.
    pass_deadline: bool = False  #: the time that is left travels with the call
    drop_expired: bool = False  #: every line throws away what has waited longer than its askers do
    query_patience: float = 0.8  #: what that means at the database; it has to be the fetch timeout
    newest_first: bool = False
    queue_cap: float = NEVER  #: in seconds of work, for every line
    slow_from: float = 0.0  #: the length of the price line at which a price takes twice as long
    slowest: float = 1.0

    # The cache.
    one_fetch: bool = False  #: one query per product at a time, shared by all who wait for it
    late_fill: bool = False  #: an answer that comes too late still goes into the cache
    serve_old: float = 0.0  #: how long an old price may be used after its time, if the database is slow
    old_after: float = 0.4  #: how long to wait for the database before that

    # The gateway.
    rate_per_customer: float = 5.0
    burst_per_customer: float = 10.0
    missing_costs: float = 4.0  #: a page for a product that does not exist costs this many pages more
    in_flight: float = NEVER  #: pages at a time; more are refused at the door
    checkout_share: float = 0.2  #: the part of every limit that only checkouts may use

    def but(self, **changes: object) -> Settings:
        """A copy with some fields changed."""
        return replace(self, **changes)


USUAL = Settings()

FIXED = USUAL.but(backoff=0.1, breaker=True, queue_cap=2.0)

FULL = USUAL.but(attempts=2, backoff=0.1, retry_budget=0.1, breaker=True, breaker_share=1.0, breaker_window=50,
                 pass_deadline=True, drop_expired=True, queue_cap=0.5, one_fetch=True, late_fill=True, serve_old=300.0, in_flight=60)
