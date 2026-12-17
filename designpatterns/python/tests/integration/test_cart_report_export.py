"""Integration: Visitor totals exported through the Template Method exporters.

The cart is priced by two visitors (tax and shipping, one amount per item);
the per-item amounts become table rows, and the same rows go out once as CSV
and once as a Markdown table. Neither pattern knows about the other: the
visitors produce integers, the exporters consume strings.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.templatemethod import CsvExporter, MarkdownTableExporter
from behavioral.visitor import Book, Electronics, Food, ShippingVisitor, ShoppingCart, TaxVisitor

pytestmark = pytest.mark.integration

COLUMNS = ["item", "price_cents", "tax_cents", "shipping_cents"]


def cart_report_rows(cart: ShoppingCart) -> list[list[str]]:
    """One row per item plus a TOTAL row, all cells as text."""
    tax, shipping = TaxVisitor(), ShippingVisitor()
    cart.accept(tax)
    cart.accept(shipping)
    items = cart.items()
    rows = [
        [item.name, str(item.price_cents), str(t), str(s)]
        for item, t, s in zip(items, tax.per_item_cents(), shipping.per_item_cents(), strict=True)
    ]
    total_price = sum(item.price_cents for item in items)
    rows.append(["TOTAL", str(total_price), str(tax.total_cents()), str(shipping.total_cents())])
    return rows


def sample_cart() -> ShoppingCart:
    return (
        ShoppingCart()
        .add(Book("Dune", 1999, 400))
        .add(Electronics("Headphones", 4999, 250))
        .add(Food("Coffee beans", 1250, 1000))
    )


def test_cart_report_as_csv() -> None:
    result = CsvExporter(COLUMNS).export(cart_report_rows(sample_cart()))
    assert result.lines == (
        "item,price_cents,tax_cents,shipping_cents",
        "Dune,1999,0,199",
        "Headphones,4999,900,599",
        "Coffee beans,1250,63,250",
        "TOTAL,8248,963,1048",
    )


def test_cart_report_as_markdown() -> None:
    result = MarkdownTableExporter(COLUMNS).export(cart_report_rows(sample_cart()))
    assert result.lines == (
        "| item | price_cents | tax_cents | shipping_cents |",
        "| --- | --- | --- | --- |",
        "| Dune | 1999 | 0 | 199 |",
        "| Headphones | 4999 | 900 | 599 |",
        "| Coffee beans | 1250 | 63 | 250 |",
        "| TOTAL | 8248 | 963 | 1048 |",
        "",
        "_4 rows_",
    )
    assert result.steps[-2:] == ("footer", "close")


def test_item_names_with_commas_survive_the_csv_export() -> None:
    cart = ShoppingCart().add(Food("Nuts, salted", 400, 200))
    assert CsvExporter(COLUMNS, include_header=False).export(cart_report_rows(cart)).lines == (
        '"Nuts, salted",400,20,150',
        "TOTAL,400,20,150",
    )
