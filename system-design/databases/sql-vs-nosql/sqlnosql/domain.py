"""One e-commerce domain, generated the same way every time.

Users buy products in orders of one to three lines and write reviews. The
same :class:`Dataset` is loaded into all four stores, so every comparison in
the lesson is the same data modelled four ways.

The generator is seeded and uses only :mod:`random` with a fixed seed, so the
golden files, the README tables and the images never change between runs.
Two kinds of skew are built in because they are what make data models differ
in practice:

* product popularity follows a Zipf law (a few products sell most), which is
  what makes one product page, one review list or one counter hot;
* each user has a favourite category and buys there most of the time, which
  gives "customers who bought X also bought Y" a real signal to find.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from dataclasses import dataclass, field

CATEGORIES: tuple[str, ...] = ("books", "electronics", "garden", "kitchen", "sports", "toys")

#: Milliseconds in a day; order and review times are ``day * DAY_MS + offset``.
DAY_MS = 86_400_000

#: The dataset covers this many days (three "months" of 30 days for the report).
DAYS = 90

#: Days per reporting month.
MONTH_DAYS = 30

#: Stock of the three limited-edition products (every other product starts with ``stock``).
LIMITED_STOCK = 20

_ADJ = ("Compact", "Classic", "Smart", "Deluxe", "Travel", "Eco", "Pro", "Mini", "Family", "Quiet")
_NOUN = {
    "books": ("Novel", "Cookbook", "Atlas", "Guide", "Anthology"),
    "electronics": ("Headphones", "Charger", "Speaker", "Camera", "Monitor"),
    "garden": ("Hose", "Planter", "Shears", "Lantern", "Seed Kit"),
    "kitchen": ("Kettle", "Pan", "Knife", "Blender", "Grinder"),
    "sports": ("Racket", "Ball", "Mat", "Bottle", "Helmet"),
    "toys": ("Puzzle", "Robot", "Kite", "Blocks", "Train"),
}


@dataclass(frozen=True)
class Line:
    """One order line: a product, a quantity and the unit price paid."""

    product_id: str
    qty: int
    unit_price_cents: int


@dataclass(frozen=True)
class Order:
    """An order by one user, with its lines."""

    order_id: str
    user_id: str
    created_ms: int
    lines: tuple[Line, ...]

    @property
    def day(self) -> int:
        """Day number of the order (0 is the first day of the dataset)."""
        return self.created_ms // DAY_MS

    @property
    def total_cents(self) -> int:
        """Sum of ``qty * unit_price_cents`` over the lines."""
        return sum(line.qty * line.unit_price_cents for line in self.lines)


@dataclass(frozen=True)
class User:
    """A customer."""

    user_id: str
    name: str
    email: str
    city: str


@dataclass(frozen=True)
class Product:
    """A product in one category, with a list price and a stock level."""

    product_id: str
    name: str
    category: str
    price_cents: int
    stock: int


@dataclass(frozen=True)
class Review:
    """A 1 to 5 star review of a product by a user."""

    review_id: str
    product_id: str
    user_id: str
    rating: int
    created_ms: int

    @property
    def day(self) -> int:
        """Day number of the review."""
        return self.created_ms // DAY_MS


@dataclass
class Dataset:
    """Everything the stores are loaded with."""

    users: list[User] = field(default_factory=list)
    products: list[Product] = field(default_factory=list)
    orders: list[Order] = field(default_factory=list)
    reviews: list[Review] = field(default_factory=list)

    def summary(self) -> dict:
        """Counts used by the README and the examples."""
        return {
            "users": len(self.users),
            "products": len(self.products),
            "categories": len(CATEGORIES),
            "orders": len(self.orders),
            "order_lines": sum(len(o.lines) for o in self.orders),
            "reviews": len(self.reviews),
            "days": DAYS,
        }


class Zipf:
    """Draw indexes ``0..n-1`` with probability proportional to ``1 / (i + 1) ** s``."""

    def __init__(self, n: int, s: float, rng: random.Random) -> None:
        """Precompute the cumulative weights."""
        self.rng = rng
        weights = [1.0 / (i + 1) ** s for i in range(n)]
        total = sum(weights)
        acc, self.cum = 0.0, []
        for w in weights:
            acc += w / total
            self.cum.append(acc)

    def draw(self) -> int:
        """One index; index 0 is the most popular."""
        u = self.rng.random()
        lo, hi = 0, len(self.cum) - 1
        while lo < hi:
            mid = (lo + hi) // 2
            if self.cum[mid] < u:
                lo = mid + 1
            else:
                hi = mid
        return lo


def user_id(i: int) -> str:
    """Stable id of the ``i``-th user."""
    return f"u{i:04d}"


def product_id(i: int) -> str:
    """Stable id of the ``i``-th product."""
    return f"p{i:04d}"


def generate(seed: int = 42, users: int = 300, products: int = 120, orders: int = 1_500, reviews: int = 900,
             stock: int = 100_000) -> Dataset:
    """Build the dataset. The defaults are what every example, test and image uses."""
    rng = random.Random(seed)
    ds = Dataset()
    cities = ("Pune", "Leeds", "Austin", "Lyon", "Osaka", "Porto", "Turin", "Perth")
    for i in range(users):
        ds.users.append(User(user_id(i), f"User {i}", f"user{i}@example.com", cities[i % len(cities)]))
    by_cat: dict[str, list[int]] = {c: [] for c in CATEGORIES}
    for i in range(products):
        cat = CATEGORIES[i % len(CATEGORIES)]
        name = f"{_ADJ[(i // len(CATEGORIES)) % len(_ADJ)]} {_NOUN[cat][(i // 7) % 5]} {i}"
        price = 500 + rng.randrange(0, 200) * 50  # 5.00 to 104.50
        limited = i % 40 == 39  # p0039, p0079, p0119: limited editions with little stock
        ds.products.append(Product(product_id(i), name, cat, price, LIMITED_STOCK if limited else stock))
        by_cat[cat].append(i)
    price = {p.product_id: p.price_cents for p in ds.products}
    # Popularity: a Zipf rank over all products, and one inside each category.
    overall = Zipf(products, 1.0, rng)
    in_cat = {c: Zipf(len(ix), 0.9, rng) for c, ix in by_cat.items()}
    who = Zipf(users, 0.8, rng)
    favourite = [CATEGORIES[rng.randrange(len(CATEGORIES))] for _ in range(users)]
    created = sorted(rng.randrange(0, DAYS * DAY_MS) for _ in range(orders))
    for n, ts in enumerate(created):
        u = who.draw()
        chosen: list[int] = []
        for _ in range(1 + (rng.random() < 0.55) + (rng.random() < 0.25)):
            if rng.random() < 0.7:
                cat = favourite[u]
                p = by_cat[cat][in_cat[cat].draw()]
            else:
                p = overall.draw()
            if p not in chosen:
                chosen.append(p)
        lines = tuple(Line(product_id(p), 1 + (rng.random() < 0.3), price[product_id(p)]) for p in chosen)
        ds.orders.append(Order(f"o{n:06d}", user_id(u), ts, lines))
    bought: dict[str, list[str]] = {}
    for o in ds.orders:
        for line in o.lines:
            bought.setdefault(o.user_id, []).append(line.product_id)
    buyers = sorted(bought)
    rtimes = sorted(rng.randrange(0, DAYS * DAY_MS) for _ in range(reviews))
    for n, ts in enumerate(rtimes):
        u = buyers[rng.randrange(len(buyers))]
        p = bought[u][rng.randrange(len(bought[u]))]
        rating = max(1, min(5, round(rng.gauss(3.9, 1.0))))
        ds.reviews.append(Review(f"r{n:06d}", p, u, rating, ts))
    return ds
