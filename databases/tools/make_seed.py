#!/usr/bin/env python3
"""Write the shared sample data, ``databases/sql/seed/<db>.sql``, for all four SQL databases.

Author: Animesh Kumar Dubey

The data is defined once, below, so the four seed scripts always hold exactly the
same rows and a lesson's ``expected.json`` can be shared by every database. Only the
types and literal syntax differ per database. Run ``python3 tools/make_seed.py``
(or ``make seed``) after changing the data, and commit the four regenerated files;
the unit tests fail if a checked-in seed differs from what this script writes.

The company in the sample: departments in a small tree, employees with managers
(for joins, recursive CTEs and ties in salary for ranking), customers, products,
orders and order items (for aggregates and window functions), and two regions'
daily sales with a few missing days (for gaps and islands, pivots and running totals).
"""

from __future__ import annotations

import sys
from pathlib import Path

SEED_DIR = Path(__file__).resolve().parent.parent / "sql" / "seed"

# column name, logical type, nullable, extra
TABLES = {
    "departments": [
        ("dept_id", "int", False, "pk"),
        ("dept_name", "str50", False, ""),
        ("parent_dept_id", "int", True, "fk:departments.dept_id"),
        ("location", "str50", False, ""),
    ],
    "employees": [
        ("emp_id", "int", False, "pk"),
        ("first_name", "str50", False, ""),
        ("last_name", "str50", False, ""),
        ("email", "str100", False, "unique"),
        ("dept_id", "int", True, "fk:departments.dept_id"),
        ("manager_id", "int", True, "fk:employees.emp_id"),
        ("job_title", "str50", False, ""),
        ("salary", "money", False, ""),
        ("hire_date", "date", False, ""),
    ],
    "customers": [
        ("customer_id", "int", False, "pk"),
        ("customer_name", "str100", False, ""),
        ("city", "str50", False, ""),
        ("country", "str50", False, ""),
        ("signup_date", "date", False, ""),
    ],
    "products": [
        ("product_id", "int", False, "pk"),
        ("product_name", "str100", False, ""),
        ("category", "str50", False, ""),
        ("unit_price", "money", False, ""),
    ],
    "orders": [
        ("order_id", "int", False, "pk"),
        ("customer_id", "int", False, "fk:customers.customer_id"),
        ("order_date", "date", False, ""),
        ("status", "str20", False, ""),
    ],
    "order_items": [
        ("order_id", "int", False, "pk,fk:orders.order_id"),
        ("product_id", "int", False, "pk,fk:products.product_id"),
        ("quantity", "int", False, ""),
        ("unit_price", "money", False, ""),
    ],
    "daily_sales": [
        ("sale_date", "date", False, "pk"),
        ("region", "str20", False, "pk"),
        ("amount", "money", False, ""),
    ],
}

DEPARTMENTS = [
    (1, "Head Office", None, "London"),
    (2, "Engineering", 1, "Bengaluru"),
    (3, "Sales", 1, "London"),
    (4, "Marketing", 3, "London"),
    (5, "Finance", 1, "Mumbai"),
    (6, "Platform", 2, "Bengaluru"),
    (7, "Data", 2, "Pune"),
    (8, "Legal", None, "London"),  # no employees: for anti-joins and outer joins
]

EMPLOYEES = [
    (1, "Asha", "Rao", "asha.rao@example.com", 1, None, "CEO", 250000, "2015-01-05"),
    (2, "Vikram", "Mehta", "vikram.mehta@example.com", 2, 1, "CTO", 210000, "2016-03-14"),
    (3, "Claire", "Dubois", "claire.dubois@example.com", 3, 1, "VP Sales", 180000, "2016-07-01"),
    (4, "Rahul", "Iyer", "rahul.iyer@example.com", 5, 1, "CFO", 190000, "2017-02-20"),
    (5, "Meera", "Nair", "meera.nair@example.com", 6, 2, "Engineering Manager", 150000, "2018-04-02"),
    (6, "Tom", "Baker", "tom.baker@example.com", 7, 2, "Engineering Manager", 150000, "2018-09-17"),
    (7, "Priya", "Shah", "priya.shah@example.com", 6, 5, "Senior Engineer", 120000, "2019-01-07"),
    (8, "Arjun", "Das", "arjun.das@example.com", 6, 5, "Senior Engineer", 120000, "2019-06-24"),
    (9, "Sara", "Khan", "sara.khan@example.com", 6, 5, "Engineer", 95000, "2021-03-01"),
    (10, "Leo", "Martin", "leo.martin@example.com", 7, 6, "Data Engineer", 110000, "2020-02-10"),
    (11, "Nina", "Patel", "nina.patel@example.com", 7, 6, "Data Scientist", 115000, "2020-11-16"),
    (12, "Omar", "Ali", "omar.ali@example.com", 7, 6, "Engineer", 95000, "2022-05-09"),
    (13, "Emma", "Clark", "emma.clark@example.com", 3, 3, "Account Executive", 90000, "2019-08-12"),
    (14, "Ravi", "Kumar", "ravi.kumar@example.com", 3, 3, "Account Executive", 85000, "2021-01-18"),
    (15, "Julia", "Rossi", "julia.rossi@example.com", 4, 3, "Marketing Lead", 100000, "2019-10-21"),
    (16, "Ken", "Sato", "ken.sato@example.com", 4, 15, "Content Writer", 70000, "2022-08-01"),
    (17, "Anita", "Bose", "anita.bose@example.com", 5, 4, "Accountant", 80000, "2020-06-15"),
    (18, "David", "Lee", "david.lee@example.com", 5, 4, "Analyst", 75000, "2023-03-27"),
    (19, "Fatima", "Zahra", "fatima.zahra@example.com", 6, 7, "Engineer", 95000, "2023-09-04"),
    (20, "Hugo", "Silva", "hugo.silva@example.com", None, 1, "Contractor", 60000, "2024-01-08"),  # no department
]

CUSTOMERS = [
    (1, "Acme Retail", "London", "UK", "2023-01-10"),
    (2, "Bharat Traders", "Mumbai", "India", "2023-02-14"),
    (3, "Cedar Books", "Manchester", "UK", "2023-03-03"),
    (4, "Delta Foods", "Pune", "India", "2023-05-21"),
    (5, "Evergreen Labs", "Berlin", "Germany", "2023-07-30"),
    (6, "Fjord Design", "Oslo", "Norway", "2023-09-12"),
    (7, "Ganga Textiles", "Kolkata", "India", "2024-01-08"),
    (8, "Harbor Tools", "Hamburg", "Germany", "2024-03-19"),
    (9, "Indigo Cafe", "Bengaluru", "India", "2024-06-01"),
    (10, "Juniper Health", "Leeds", "UK", "2024-11-25"),  # never ordered
]

PRODUCTS = [
    (1, "SQL Pocket Guide", "Books", 25),
    (2, "Designing Data Systems", "Books", 45),
    (3, "Mechanical Keyboard", "Electronics", 120),
    (4, "Noise Cancelling Headphones", "Electronics", 200),
    (5, "USB-C Hub", "Electronics", 40),
    (6, "Standing Desk", "Home", 350),
    (7, "Desk Lamp", "Home", 35),
    (8, "Office Chair", "Home", 250),
    (9, "Monitor Arm", "Home", 80),
    (10, "Webcam", "Electronics", 70),  # never ordered
]

ORDERS = [
    (1, 1, "2024-01-15", "delivered"),
    (2, 2, "2024-01-20", "delivered"),
    (3, 1, "2024-02-02", "delivered"),
    (4, 3, "2024-02-11", "cancelled"),
    (5, 4, "2024-03-05", "delivered"),
    (6, 2, "2024-03-18", "delivered"),
    (7, 5, "2024-04-09", "delivered"),
    (8, 6, "2024-04-22", "delivered"),
    (9, 1, "2024-05-14", "delivered"),
    (10, 7, "2024-06-03", "delivered"),
    (11, 3, "2024-06-27", "delivered"),
    (12, 8, "2024-07-08", "delivered"),
    (13, 2, "2024-08-19", "delivered"),
    (14, 9, "2024-09-02", "delivered"),
    (15, 4, "2024-09-30", "cancelled"),
    (16, 5, "2024-10-14", "delivered"),
    (17, 1, "2024-11-05", "delivered"),
    (18, 6, "2024-11-29", "delivered"),
    (19, 2, "2024-12-12", "delivered"),
    (20, 7, "2025-01-06", "shipped"),
    (21, 8, "2025-01-21", "shipped"),
    (22, 9, "2025-02-03", "shipped"),
    (23, 1, "2025-02-17", "pending"),
    (24, 3, "2025-03-01", "pending"),
]

ORDER_ITEMS = [
    (1, 1, 2, 25), (1, 3, 1, 120),
    (2, 2, 3, 45), (2, 7, 2, 35),
    (3, 4, 1, 200),
    (4, 6, 1, 350),
    (5, 1, 5, 25), (5, 5, 2, 40),
    (6, 8, 2, 250), (6, 9, 2, 80),
    (7, 3, 2, 120), (7, 4, 2, 200),
    (8, 6, 1, 350), (8, 7, 1, 35),
    (9, 2, 1, 45), (9, 5, 3, 40),
    (10, 8, 1, 250),
    (11, 1, 1, 25), (11, 2, 1, 45),
    (12, 9, 4, 80), (12, 3, 1, 120),
    (13, 4, 1, 180),  # discounted price: differs from the list price
    (14, 7, 6, 35),
    (15, 5, 1, 40),
    (16, 6, 2, 350), (16, 8, 2, 250),
    (17, 3, 1, 120), (17, 9, 1, 80),
    (18, 2, 2, 45),
    (19, 1, 4, 25), (19, 4, 1, 200),
    (20, 5, 2, 40),
    (21, 6, 1, 330),
    (22, 7, 2, 35), (22, 1, 1, 25),
    (23, 4, 1, 200),
    (24, 2, 1, 45),
]

# North skips 2025-01-04, 2025-01-05 and 2025-01-09 (gaps and islands); South has every day.
_NORTH = {1: 120, 2: 135, 3: 110, 6: 150, 7: 160, 8: 140, 10: 175, 11: 180, 12: 165, 13: 190, 14: 200}
_SOUTH = {1: 90, 2: 95, 3: 100, 4: 80, 5: 85, 6: 110, 7: 105, 8: 120, 9: 115, 10: 125, 11: 130, 12: 120, 13: 135, 14: 140}
DAILY_SALES = sorted(
    [(f"2025-01-{d:02d}", "North", a) for d, a in _NORTH.items()]
    + [(f"2025-01-{d:02d}", "South", a) for d, a in _SOUTH.items()]
)

DATA = {
    "departments": DEPARTMENTS,
    "employees": EMPLOYEES,
    "customers": CUSTOMERS,
    "products": PRODUCTS,
    "orders": ORDERS,
    "order_items": ORDER_ITEMS,
    "daily_sales": DAILY_SALES,
}

TYPES = {
    "postgresql": {"int": "INTEGER", "str20": "VARCHAR(20)", "str50": "VARCHAR(50)", "str100": "VARCHAR(100)", "money": "NUMERIC(10,2)", "date": "DATE"},
    "mysql": {"int": "INT", "str20": "VARCHAR(20)", "str50": "VARCHAR(50)", "str100": "VARCHAR(100)", "money": "DECIMAL(10,2)", "date": "DATE"},
    "oracle": {"int": "NUMBER(10)", "str20": "VARCHAR2(20)", "str50": "VARCHAR2(50)", "str100": "VARCHAR2(100)", "money": "NUMBER(10,2)", "date": "DATE"},
    "sqlserver": {"int": "INT", "str20": "VARCHAR(20)", "str50": "VARCHAR(50)", "str100": "VARCHAR(100)", "money": "DECIMAL(10,2)", "date": "DATE"},
}


def literal(dialect: str, logical: str, value) -> str:
    if value is None:
        return "NULL"
    if logical == "date":
        # ANSI DATE literals work in PostgreSQL, MySQL and Oracle; SQL Server converts an
        # ISO 'YYYY-MM-DD' string to DATE implicitly (and has no DATE '...' literal).
        return f"'{value}'" if dialect == "sqlserver" else f"DATE '{value}'"
    if logical.startswith("str"):
        return "'" + str(value).replace("'", "''") + "'"
    return str(value)


def render(dialect: str) -> str:
    t = TYPES[dialect]
    out = [
        f"-- Shared sample data for the SQL lessons ({dialect}).",
        "-- Generated by databases/tools/make_seed.py: edit the data there, then run `make seed`.",
        "-- Author: Animesh Kumar Dubey",
        "--",
        "-- The lesson runner loads this into each lesson's own schema before the lesson runs.",
        "-- To follow a lesson by hand, run this file first in an empty schema/database.",
        "",
    ]
    for table, cols in TABLES.items():
        lines = []
        pks = [c for c, _, _, extra in cols if "pk" in extra.split(",")]
        for name, logical, nullable, extra in cols:
            col = f"    {name} {t[logical]}" + ("" if nullable else " NOT NULL")
            lines.append(col)
        lines.append(f"    CONSTRAINT pk_{table} PRIMARY KEY ({', '.join(pks)})")
        for name, _, _, extra in cols:
            if "unique" in extra:
                lines.append(f"    CONSTRAINT uq_{table}_{name} UNIQUE ({name})")
        for name, _, _, extra in cols:
            for part in extra.split(","):
                if part.startswith("fk:"):
                    ref_table, ref_col = part[3:].split(".")
                    lines.append(
                        f"    CONSTRAINT fk_{table}_{name} FOREIGN KEY ({name}) REFERENCES {ref_table} ({ref_col})"
                    )
        out.append(f"CREATE TABLE {table} (\n" + ",\n".join(lines) + "\n);")
        out.append("")
    for table, rows in DATA.items():
        cols = TABLES[table]
        names = ", ".join(c[0] for c in cols)
        for row in rows:
            vals = ", ".join(literal(dialect, c[1], v) for c, v in zip(cols, row))
            out.append(f"INSERT INTO {table} ({names}) VALUES ({vals});")
        out.append("")
    if dialect == "oracle":
        out.append("COMMIT;")
        out.append("")
    return "\n".join(out)


def main() -> int:
    """Write the four seed files (``--check``: only report whether they are up to date)."""
    check = "--check" in sys.argv
    stale = []
    for dialect in TYPES:
        path = SEED_DIR / f"{dialect}.sql"
        text = render(dialect)
        if check:
            if not path.exists() or path.read_text() != text:
                stale.append(path.name)
        else:
            SEED_DIR.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
            print(f"wrote {path}")
    if stale:
        print("stale seed files (run `make seed`):", ", ".join(stale))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
