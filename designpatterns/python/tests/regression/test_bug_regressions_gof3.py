"""Named regressions for Template Method, Visitor and Interpreter.

Each test name states the bug it guards against.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

import pytest

from behavioral.interpreter import evaluate, parse
from behavioral.templatemethod import CsvExporter, DataExporter, ExportError
from behavioral.visitor import Food, ShoppingCart, TaxVisitor

pytestmark = pytest.mark.regression


def test_csv_quote_inside_a_value_must_be_doubled() -> None:
    """Bug: wrapping the value in quotes without doubling the inner ones ends the field early."""
    assert CsvExporter(["q"], include_header=False).export([['5" disk']]).lines == ('"5"" disk"',)


def test_row_width_mismatch_must_fail_before_open() -> None:
    """Bug: validating inside the row loop wrote the header and the first rows, then failed."""
    calls: list[str] = []

    class SpyExporter(DataExporter):
        def header_lines(self, columns: Sequence[str]) -> list[str]:
            calls.append("header")
            return ["h"]

        def format_row(self, row: Sequence[str]) -> str:
            calls.append("row")
            return ",".join(row)

    with pytest.raises(ExportError):
        SpyExporter(["a", "b"]).export([["1", "2"], ["3"]])
    assert calls == []


def test_tax_is_rounded_per_item_not_on_the_total() -> None:
    """Bug: summing exact taxes and rounding once gave 1 cent for two 10-cent food items, not 2."""
    tax = TaxVisitor()
    ShoppingCart().add(Food("Gum", 10, 5)).add(Food("Mint", 10, 5)).accept(tax)
    assert tax.total_cents() == 2


def test_subtraction_is_left_associative() -> None:
    """Bug: parsing ``term ("-" expression)?`` (right recursion) made 10 - 3 - 2 equal 9."""
    assert parse("10 - 3 - 2").to_string() == "((10 - 3) - 2)"
    assert evaluate("10 - 3 - 2") == 5
    assert evaluate("64 / 4 / 2") == 8


def test_division_truncates_toward_zero_not_floor() -> None:
    """Bug: Python's ``//`` floors, so -7 / 2 gave -4 instead of -3 like every other language."""
    assert evaluate("-7 / 2") == -3
    assert evaluate("7 / -2") == -3
