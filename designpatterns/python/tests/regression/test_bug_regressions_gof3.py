"""Named regressions for Template Method, Visitor and Interpreter.

Each test name states the bug it guards against.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

import pytest

from behavioral.interpreter import ExpressionSyntaxError, evaluate, parse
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


@pytest.mark.parametrize(
    "source",
    ["(" * 100_000 + "1" + ")" * 100_000, "-" * 100_000 + "1", "1" + "+1" * 100_000, "9" * 5_000],
    ids=["parentheses", "minus signs", "long sum", "long literal"],
)
def test_huge_input_is_a_syntax_error(source: str) -> None:
    """Bug: deep or long input raised ``RecursionError``, a 5,000-digit literal a plain ``ValueError``."""
    with pytest.raises(ExpressionSyntaxError):
        evaluate(source)


def test_nesting_and_token_limits_are_inclusive() -> None:
    """Exactly 100 levels and 999 tokens are fine; one more level or 1,001 tokens are not."""
    assert evaluate("(" * 100 + "1" + ")" * 100) == 1
    assert evaluate("-" * 100 + "1") == 1
    assert evaluate("1" + "+1" * 499) == 500
    assert evaluate("(1)" + "+(1)" * 149) == 150  # closed groups do not add up
    for source in ("(" * 101 + "1" + ")" * 101, "-" * 50 + "(" * 51 + "1" + ")" * 51, "1" + "+1" * 500):
        with pytest.raises(ExpressionSyntaxError):
            parse(source)


def test_leading_zeros_do_not_make_a_literal_too_large() -> None:
    """Bug: a digit count that included leading zeros; ``int`` also refuses more than 4,300 digits."""
    assert evaluate("0" * 20 + "1") == 1
    assert evaluate("0" * 5_000 + "1") == 1
    with pytest.raises(ExpressionSyntaxError):
        parse("0009007199254740992")
