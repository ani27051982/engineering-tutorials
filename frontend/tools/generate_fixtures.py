#!/usr/bin/env python3
"""Generate the shared frontend fixtures and the demo API data.

Two kinds of output:

* ``frontend/fixtures/regression/*.json``: golden cases produced by the
  reference in ``reference.py``. Every project's ``make test-regression`` reads
  them and must reproduce every expected value.
* ``frontend/fixtures/api/*.json``: the demo data the apps show (products,
  orders, the demo user). It is also copied into each project, because a
  built app can only fetch files that ship with it:
  Angular and React apps get ``public/api/``, Next.js and NestJS get ``data/``.

Never edit the generated files by hand. Change the data or the cases here,
run ``python3 frontend/tools/generate_fixtures.py`` (or ``make fixtures`` from
the repo root) and commit the result. CI fails if the files are stale.

Encoding: ``null`` means "returns nothing", ``"error"`` means "must fail", and
all money is in integer cents.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import reference as ref  # noqa: E402

FRONTEND = Path(__file__).resolve().parent.parent
REG_DIR = FRONTEND / "fixtures" / "regression"
API_DIR = FRONTEND / "fixtures" / "api"
ERROR = ref.ERROR

# --------------------------------------------------------------------------- demo data

PRODUCTS = [
    {"id": 1, "name": "Clean Code", "category": "books", "priceCents": 3299, "stock": 5, "rating": 47},
    {"id": 2, "name": "The Pragmatic Programmer", "category": "books", "priceCents": 4199, "stock": 3, "rating": 48},
    {"id": 3, "name": "Designing Data-Intensive Applications", "category": "books", "priceCents": 4599, "stock": 2, "rating": 49},
    {"id": 4, "name": "Mechanical Keyboard", "category": "electronics", "priceCents": 8999, "stock": 4, "rating": 45},
    {"id": 5, "name": "Noise-Cancelling Headphones", "category": "electronics", "priceCents": 19999, "stock": 2, "rating": 46},
    {"id": 6, "name": "USB-C Hub", "category": "electronics", "priceCents": 2999, "stock": 10, "rating": 41},
    {"id": 7, "name": "Chef's Knife", "category": "kitchen", "priceCents": 5499, "stock": 6, "rating": 47},
    {"id": 8, "name": "Cast Iron Skillet", "category": "kitchen", "priceCents": 3999, "stock": 0, "rating": 48},
    {"id": 9, "name": "Pour-Over Coffee Set", "category": "kitchen", "priceCents": 2999, "stock": 7, "rating": 44},
    {"id": 10, "name": "Wooden Puzzle", "category": "toys", "priceCents": 1499, "stock": 8, "rating": 43},
    {"id": 11, "name": "Building Blocks Set", "category": "toys", "priceCents": 4999, "stock": 1, "rating": 49},
    {"id": 12, "name": "Kite", "category": "toys", "priceCents": 1999, "stock": 5, "rating": 42},
]

ORDERS = [
    {"id": 1001, "customer": "Asha Rao", "category": "books", "totalCents": 7498, "status": "paid", "createdAt": "2026-11-02"},
    {"id": 1002, "customer": "Ben Ortiz", "category": "electronics", "totalCents": 19999, "status": "paid", "createdAt": "2026-11-03"},
    {"id": 1003, "customer": "Chen Li", "category": "kitchen", "totalCents": 5499, "status": "refunded", "createdAt": "2026-11-05"},
    {"id": 1004, "customer": "Divya Nair", "category": "toys", "totalCents": 3498, "status": "paid", "createdAt": "2026-11-06"},
    {"id": 1005, "customer": "Elena Petrova", "category": "electronics", "totalCents": 11998, "status": "paid", "createdAt": "2026-11-08"},
    {"id": 1006, "customer": "Farid Khan", "category": "books", "totalCents": 4599, "status": "pending", "createdAt": "2026-11-09"},
    {"id": 1007, "customer": "Grace Kim", "category": "kitchen", "totalCents": 8498, "status": "paid", "createdAt": "2026-11-11"},
    {"id": 1008, "customer": "Hiro Tanaka", "category": "toys", "totalCents": 4999, "status": "paid", "createdAt": "2026-11-12"},
    {"id": 1009, "customer": "Isha Verma", "category": "books", "totalCents": 3299, "status": "paid", "createdAt": "2026-11-14"},
    {"id": 1010, "customer": "Jonas Berg", "category": "electronics", "totalCents": 8999, "status": "refunded", "createdAt": "2026-11-15"},
    {"id": 1011, "customer": "Kavya Iyer", "category": "kitchen", "totalCents": 2999, "status": "paid", "createdAt": "2026-11-17"},
    {"id": 1012, "customer": "Liam Walsh", "category": "electronics", "totalCents": 2999, "status": "pending", "createdAt": "2026-11-18"},
    {"id": 1013, "customer": "Maya Cohen", "category": "books", "totalCents": 8798, "status": "paid", "createdAt": "2026-11-20"},
    {"id": 1014, "customer": "Nikhil Das", "category": "toys", "totalCents": 1999, "status": "paid", "createdAt": "2026-11-22"},
    {"id": 1015, "customer": "Olivia Brown", "category": "electronics", "totalCents": 28998, "status": "paid", "createdAt": "2026-11-24"},
    {"id": 1016, "customer": "Priya Shah", "category": "kitchen", "totalCents": 5499, "status": "paid", "createdAt": "2026-11-26"},
]

# The one account the demo apps accept. A real app never ships a password to
# the browser; the single-page apps keep it in an auth service that stands in
# for a backend, and Next.js and NestJS check it on the server.
DEMO_USER = {"email": "demo@example.com", "password": "Passw0rd!", "name": "Demo User"}
USERS = [DEMO_USER, {"email": "admin@example.com", "password": "Adm1nPass!", "name": "Admin User"}]


def write(path: Path, payload) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n")
    print(f"wrote {path.relative_to(FRONTEND.parent)}")


def run_script(obj, ops):
    """Apply ``[op, *args]`` to ``obj`` and collect each result or ``"error"``."""
    out = []
    for op, *args in ops:
        try:
            out.append(getattr(obj, op)(*args))
        except ref.LessonError:
            out.append(ERROR)
    return out


# --------------------------------------------------------------------------- cases


def money_cases():
    values = [0, 5, 99, 100, 1234, 3299, 100000, 123456, 19999, 1000000000, -5, -123456]
    return [{"name": f"cents_{v}", "cents": v, "expected": ref.format_cents(v)} for v in values]


TODO_SCRIPTS = {
    "add_and_count": [["add", "Buy milk"], ["add", "  Walk the dog  "], ["remaining"], ["remaining_label"], ["visible", "all"]],
    "blank_titles_rejected": [["add", ""], ["add", "   "], ["add", "x" * 101], ["add", "y" * 100], ["remaining"]],
    "toggle_and_filters": [
        ["add", "a"], ["add", "b"], ["add", "c"], ["toggle", 2], ["visible", "active"], ["visible", "completed"],
        ["remaining_label"], ["toggle", 2], ["visible", "completed"], ["toggle", 99],
    ],
    "rename": [["add", "draft"], ["rename", 1, "  final  "], ["visible", "all"], ["rename", 1, " "], ["visible", "all"], ["rename", 7, "x"]],
    "remove_never_reuses_ids": [["add", "one"], ["add", "two"], ["remove", 1], ["add", "three"], ["toggle", 3], ["visible", "all"], ["remove", 1]],
    "clear_completed": [
        ["add", "a"], ["add", "b"], ["add", "c"], ["toggle", 1], ["toggle", 3], ["clear_completed"],
        ["visible", "all"], ["clear_completed"], ["remaining_label"],
    ],
    "unknown_filter": [["add", "a"], ["visible", "done"], ["visible", "all"]],
    "empty_list": [["remaining"], ["remaining_label"], ["visible", "all"], ["clear_completed"]],
}


def todo_cases():
    cases = []
    for name, ops in TODO_SCRIPTS.items():
        cases.append({"name": name, "ops": ops, "expected": run_script(ref.TodoList(), ops)})
    return cases


CATALOG_QUERIES = [
    ("default_sort_by_name", {"search": "", "category": "all", "sort": "name"}),
    ("price_ascending_ties_by_name", {"search": "", "category": "all", "sort": "price-asc"}),
    ("price_descending_ties_by_name", {"search": "", "category": "all", "sort": "price-desc"}),
    ("search_is_case_insensitive", {"search": "SET", "category": "all", "sort": "name"}),
    ("search_is_trimmed", {"search": "  kni  ", "category": "all", "sort": "name"}),
    ("category_only", {"search": "", "category": "toys", "sort": "price-asc"}),
    ("search_and_category", {"search": "c", "category": "kitchen", "sort": "price-desc"}),
    ("no_match", {"search": "laptop", "category": "all", "sort": "name"}),
    ("unknown_category_matches_nothing", {"search": "", "category": "garden", "sort": "name"}),
    ("unknown_sort_is_error", {"search": "", "category": "all", "sort": "rating"}),
]


def catalog_cases():
    cases = []
    for name, query in CATALOG_QUERIES:
        try:
            expected = [p["id"] for p in ref.filter_products(PRODUCTS, **query)]
        except ref.LessonError:
            expected = ERROR
        cases.append({"name": name, "query": query, "expectedIds": expected})
    return {"categories": ref.categories(PRODUCTS), "queries": cases}


CART_SCRIPTS = {
    "add_and_total": [["add", 1], ["add", 1], ["add", 6], ["count"], ["total"], ["snapshot"]],
    "stock_limit": [["add", 11], ["can_add", 11], ["add", 11], ["count"], ["can_add", 5]],
    "out_of_stock": [["can_add", 8], ["add", 8], ["count"]],
    "unknown_product": [["add", 99], ["can_add", 99], ["remove", 99]],
    "remove_decrements_then_drops": [["add", 4], ["add", 4], ["add", 10], ["remove", 4], ["snapshot"], ["remove", 4], ["snapshot"], ["total"], ["remove", 4]],
    "clear": [["add", 5], ["add", 12], ["clear"], ["count"], ["total"], ["snapshot"]],
    "line_order_is_first_add": [["add", 9], ["add", 2], ["add", 9], ["snapshot"], ["total"]],
}


def cart_cases():
    return [{"name": n, "ops": ops, "expected": run_script(ref.Cart(PRODUCTS), ops)} for n, ops in CART_SCRIPTS.items()]


LOGIN_INPUTS = [
    ("valid", "demo@example.com", "Passw0rd!"),
    ("both_empty", "", ""),
    ("email_only_spaces", "   ", "Passw0rd!"),
    ("email_without_at", "demo.example.com", "Passw0rd!"),
    ("email_without_dot_after_at", "demo@example", "Passw0rd!"),
    ("email_with_space", "de mo@example.com", "Passw0rd!"),
    ("email_trimmed", "  demo@example.com  ", "Passw0rd!"),
    ("password_too_short", "demo@example.com", "short"),
    ("password_exactly_eight", "demo@example.com", "12345678"),
    ("password_spaces_count", "demo@example.com", "        "),
]


def validation_cases():
    return [{"name": n, "email": e, "password": p, "expected": ref.validate_login(e, p)} for n, e, p in LOGIN_INPUTS]


AUTH_INPUTS = [
    ("demo_user", "demo@example.com", "Passw0rd!"),
    ("email_case_and_spaces_ignored", "  DEMO@Example.com ", "Passw0rd!"),
    ("password_is_case_sensitive", "demo@example.com", "passw0rd!"),
    ("wrong_password", "demo@example.com", "Password1"),
    ("unknown_user", "nobody@example.com", "Passw0rd!"),
    ("second_user", "admin@example.com", "Adm1nPass!"),
    ("other_users_password", "demo@example.com", "Adm1nPass!"),
]


def auth_cases():
    return {
        "users": USERS,
        "cases": [{"name": n, "email": e, "password": p, "expected": ref.authenticate(USERS, e, p)} for n, e, p in AUTH_INPUTS],
    }


def dashboard_cases():
    tie = [
        {"id": 1, "customer": "A", "category": "toys", "totalCents": 500, "status": "paid", "createdAt": "2026-01-01"},
        {"id": 2, "customer": "B", "category": "books", "totalCents": 500, "status": "paid", "createdAt": "2026-01-02"},
        {"id": 3, "customer": "C", "category": "books", "totalCents": 999, "status": "refunded", "createdAt": "2026-01-03"},
    ]
    rounding = [
        {"id": 1, "customer": "A", "category": "kitchen", "totalCents": 100, "status": "paid", "createdAt": "2026-01-01"},
        {"id": 2, "customer": "B", "category": "kitchen", "totalCents": 101, "status": "paid", "createdAt": "2026-01-02"},
        {"id": 3, "customer": "C", "category": "kitchen", "totalCents": 101, "status": "paid", "createdAt": "2026-01-03"},
    ]
    nothing_paid = [
        {"id": 1, "customer": "A", "category": "toys", "totalCents": 700, "status": "refunded", "createdAt": "2026-01-01"},
        {"id": 2, "customer": "B", "category": "books", "totalCents": 300, "status": "pending", "createdAt": "2026-01-02"},
    ]
    sets = [("demo_orders", ORDERS), ("empty", []), ("category_tie_breaks_by_name", tie),
            ("average_rounds_down", rounding), ("nothing_paid", nothing_paid)]
    return [{"name": n, "orders": o, "expected": ref.compute_stats(o)} for n, o in sets]


# --------------------------------------------------------------------------- output


def project_dirs():
    """Every project that ships the demo data, and where it keeps it."""
    for framework, sub in (("angular", "public/api"), ("react", "public/api"), ("nextjs", "data"), ("nestjs", "data")):
        for project in sorted((FRONTEND / framework).glob("v*")):
            if project.is_dir():
                yield project / sub


def main() -> None:
    write(REG_DIR / "money.json", {"format_cents": money_cases()})
    write(REG_DIR / "todos.json", {"scripts": todo_cases()})
    write(REG_DIR / "catalog.json", catalog_cases() | {"products": PRODUCTS})
    write(REG_DIR / "cart.json", {"products": PRODUCTS, "scripts": cart_cases()})
    write(REG_DIR / "validation.json", {"validate_login": validation_cases()})
    write(REG_DIR / "auth.json", auth_cases())
    write(REG_DIR / "dashboard.json", {"compute_stats": dashboard_cases()})

    api = {"products.json": PRODUCTS, "orders.json": ORDERS}
    for name, payload in api.items():
        write(API_DIR / name, payload)
    for target in project_dirs():
        for name, payload in api.items():
            write(target / name, payload)


if __name__ == "__main__":
    main()
