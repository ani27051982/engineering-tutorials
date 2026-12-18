"""The small helpdesk domain shared by the lessons (plain data, no AI).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field
from decimal import Decimal


@dataclass(frozen=True)
class Customer:
    id: str
    email: str
    name: str
    plan: str


@dataclass(frozen=True)
class Invoice:
    id: str
    customer_id: str
    amount: Decimal
    status: str  # "paid" or "open"


@dataclass(frozen=True)
class Refund:
    invoice_id: str
    amount: Decimal


@dataclass
class HelpdeskDeps:
    """Everything a run needs from the outside world, injected per run.

    Tools read and write through this object, never through globals, so a test can
    pass an in-memory copy and a production run can pass real clients."""

    customers: dict[str, Customer]
    invoices: dict[str, Invoice]
    refunds: list[Refund] = field(default_factory=list)
    auto_refund_limit: Decimal = Decimal("50")


def sample_deps() -> HelpdeskDeps:
    customers = {
        "cus_1": Customer("cus_1", "ana@example.com", "Ana Silva", "pro"),
        "cus_2": Customer("cus_2", "raj@example.com", "Raj Mehta", "free"),
    }
    invoices = {
        "inv_100": Invoice("inv_100", "cus_1", Decimal("29.00"), "paid"),
        "inv_101": Invoice("inv_101", "cus_1", Decimal("29.00"), "paid"),
        "inv_200": Invoice("inv_200", "cus_2", Decimal("120.00"), "paid"),
    }
    return HelpdeskDeps(customers=customers, invoices=invoices)
