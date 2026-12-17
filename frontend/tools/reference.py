"""Reference implementation of the shared frontend lesson logic.

Every Angular, React, Next.js and NestJS project in ``frontend/`` implements the
same five pieces of pure logic in TypeScript: money formatting, a todo list, a
product catalogue with a cart, login validation plus authentication, and the
dashboard statistics. This module is the single, deliberately boring source of
truth for that behaviour. ``generate_fixtures.py`` feeds hand-picked inputs
through it and writes the results to ``frontend/fixtures/regression``; every
project's regression suite must reproduce those files exactly.

The behaviour is described in words in ``frontend/contracts/logic.md``. When the
contract and the generated fixture disagree, the fixture wins.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re
from copy import deepcopy

ERROR = "error"


class LessonError(Exception):
    """Raised for any input the contract calls an error."""


# --------------------------------------------------------------------------- money


def format_cents(cents: int) -> str:
    """Format integer cents as US dollars: 123456 -> "$1,234.56", -5 -> "-$0.05"."""
    sign = "-" if cents < 0 else ""
    cents = abs(cents)
    dollars, rem = divmod(cents, 100)
    return f"{sign}${dollars:,}.{rem:02d}"


# --------------------------------------------------------------------------- todos

MAX_TITLE = 100
FILTERS = ("all", "active", "completed")


def todo_title(title: str) -> str:
    """Trim and validate a todo title. Blank or longer than 100 characters is an error."""
    clean = title.strip()
    if not clean:
        raise LessonError("Title is required")
    if len(clean) > MAX_TITLE:
        raise LessonError("Title must be 100 characters or fewer")
    return clean


class TodoList:
    """Immutable-style todo state, mirrored by every project's ``todos`` module.

    ids start at 1 and are never reused, even after a todo is removed.
    """

    def __init__(self) -> None:
        self.todos: list[dict] = []
        self.next_id = 1

    def _find(self, todo_id: int) -> dict:
        for todo in self.todos:
            if todo["id"] == todo_id:
                return todo
        raise LessonError(f"No todo with id {todo_id}")

    def add(self, title: str) -> int:
        todo = {"id": self.next_id, "title": todo_title(title), "done": False}
        self.todos.append(todo)
        self.next_id += 1
        return todo["id"]

    def toggle(self, todo_id: int) -> bool:
        todo = self._find(todo_id)
        todo["done"] = not todo["done"]
        return todo["done"]

    def rename(self, todo_id: int, title: str) -> None:
        todo = self._find(todo_id)
        todo["title"] = todo_title(title)

    def remove(self, todo_id: int) -> None:
        self._find(todo_id)
        self.todos = [t for t in self.todos if t["id"] != todo_id]

    def clear_completed(self) -> int:
        before = len(self.todos)
        self.todos = [t for t in self.todos if not t["done"]]
        return before - len(self.todos)

    def visible(self, flt: str) -> list[str]:
        if flt not in FILTERS:
            raise LessonError(f"Unknown filter {flt}")
        if flt == "active":
            return [t["title"] for t in self.todos if not t["done"]]
        if flt == "completed":
            return [t["title"] for t in self.todos if t["done"]]
        return [t["title"] for t in self.todos]

    def remaining(self) -> int:
        return sum(1 for t in self.todos if not t["done"])

    def remaining_label(self) -> str:
        n = self.remaining()
        return f"{n} item left" if n == 1 else f"{n} items left"


# --------------------------------------------------------------------------- catalogue

SORTS = ("name", "price-asc", "price-desc")


def _name_key(product: dict) -> str:
    return product["name"].lower()


def filter_products(products: list[dict], search: str = "", category: str = "all", sort: str = "name") -> list[dict]:
    """Search (case-insensitive substring of the name, trimmed), category, then sort.

    ``name`` sorts A to Z ignoring case. The price sorts break ties by name A to Z.
    An unknown sort is an error; an unknown category simply matches nothing.
    """
    if sort not in SORTS:
        raise LessonError(f"Unknown sort {sort}")
    needle = search.strip().lower()
    result = [p for p in products if needle in p["name"].lower()]
    if category != "all":
        result = [p for p in result if p["category"] == category]
    result.sort(key=_name_key)
    if sort == "price-asc":
        result.sort(key=lambda p: p["priceCents"])  # stable: name order kept for ties
    elif sort == "price-desc":
        result.sort(key=lambda p: -p["priceCents"])
    return result


def categories(products: list[dict]) -> list[str]:
    return sorted({p["category"] for p in products})


class Cart:
    """Cart lines in the order products were first added."""

    def __init__(self, products: list[dict]) -> None:
        self.products = {p["id"]: p for p in products}
        self.lines: list[dict] = []

    def _line(self, product_id: int):
        for line in self.lines:
            if line["productId"] == product_id:
                return line
        return None

    def add(self, product_id: int) -> int:
        product = self.products.get(product_id)
        if product is None:
            raise LessonError("Unknown product")
        line = self._line(product_id)
        qty = (line["qty"] if line else 0) + 1
        if qty > product["stock"]:
            raise LessonError("Not enough stock")
        if line:
            line["qty"] = qty
        else:
            self.lines.append({"productId": product_id, "qty": qty})
        return qty

    def remove(self, product_id: int) -> int:
        line = self._line(product_id)
        if line is None:
            raise LessonError("Not in cart")
        line["qty"] -= 1
        if line["qty"] == 0:
            self.lines.remove(line)
        return line["qty"]

    def clear(self) -> None:
        self.lines = []

    def count(self) -> int:
        return sum(line["qty"] for line in self.lines)

    def total(self) -> int:
        return sum(self.products[line["productId"]]["priceCents"] * line["qty"] for line in self.lines)

    def can_add(self, product_id: int) -> bool:
        product = self.products.get(product_id)
        if product is None:
            return False
        line = self._line(product_id)
        return (line["qty"] if line else 0) < product["stock"]

    def snapshot(self) -> list[list[int]]:
        return [[line["productId"], line["qty"]] for line in self.lines]


# --------------------------------------------------------------------------- login

EMAIL_RE = re.compile(r"^[^\s@]+@[^\s@]+\.[^\s@]+$")
MIN_PASSWORD = 8


def validate_login(email: str, password: str) -> dict:
    """Field errors for the sign-in form; ``None`` means the field is valid."""
    email = email.strip()
    errors = {"email": None, "password": None}
    if not email:
        errors["email"] = "Email is required"
    elif not EMAIL_RE.match(email):
        errors["email"] = "Enter a valid email"
    if not password:
        errors["password"] = "Password is required"
    elif len(password) < MIN_PASSWORD:
        errors["password"] = "Password must be at least 8 characters"
    return errors


def authenticate(users: list[dict], email: str, password: str):
    """Email matches trimmed and case-insensitive; the password must match exactly."""
    wanted = email.strip().lower()
    for user in users:
        if user["email"].lower() == wanted and user["password"] == password:
            return {"email": user["email"], "name": user["name"]}
    return None


# --------------------------------------------------------------------------- dashboard


def compute_stats(orders: list[dict]) -> dict:
    """Dashboard numbers. Only ``paid`` orders count towards revenue.

    averageOrderCents rounds down. revenueByCategory lists categories with at
    least one paid order, highest revenue first, ties by name A to Z.
    topCategory is the first of that list, or None when nothing is paid.
    """
    paid = [o for o in orders if o["status"] == "paid"]
    revenue = sum(o["totalCents"] for o in paid)
    by_cat: dict[str, int] = {}
    for o in paid:
        by_cat[o["category"]] = by_cat.get(o["category"], 0) + o["totalCents"]
    rows = sorted(by_cat.items(), key=lambda kv: (-kv[1], kv[0]))
    return {
        "revenueCents": revenue,
        "paidCount": len(paid),
        "averageOrderCents": revenue // len(paid) if paid else 0,
        "refundedCount": sum(1 for o in orders if o["status"] == "refunded"),
        "pendingCount": sum(1 for o in orders if o["status"] == "pending"),
        "topCategory": rows[0][0] if rows else None,
        "revenueByCategory": [{"category": c, "revenueCents": v} for c, v in rows],
    }


def clone(value):
    return deepcopy(value)
