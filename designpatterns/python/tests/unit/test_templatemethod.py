"""Unit tests for the Template Method pattern (behavioral/templatemethod).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

import pytest

from behavioral.templatemethod import (
    CsvExporter,
    DataExporter,
    ExportError,
    MarkdownTableExporter,
    create_exporter,
    csv_field,
    markdown_cell,
)

pytestmark = pytest.mark.unit


def test_csv_writes_header_then_rows_in_template_order() -> None:
    result = CsvExporter(["sku", "qty"]).export([["A1", "3"], ["B2", "10"]])
    assert result.lines == ("sku,qty", "A1,3", "B2,10")
    assert result.steps == ("open", "header", "row:1", "row:2", "close")


def test_csv_without_header_skips_the_hook_step() -> None:
    result = CsvExporter(["a"], include_header=False).export([["1"]])
    assert result.lines == ("1",)
    assert result.steps == ("open", "row:1", "close")


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        ("plain", "plain"),
        ("", ""),
        (" padded ", " padded "),
        ("a,b", '"a,b"'),
        ('say "hi"', '"say ""hi"""'),
        ("two\nlines", '"two\nlines"'),
        ("carriage\rreturn", '"carriage\rreturn"'),
    ],
)
def test_csv_field_quoting(value: str, expected: str) -> None:
    assert csv_field(value) == expected


def test_csv_header_is_quoted_like_a_row() -> None:
    assert CsvExporter(["last, first"]).export([]).lines == ('"last, first"',)


def test_markdown_header_separator_rows_and_footer() -> None:
    result = MarkdownTableExporter(["item", "price"]).export([["Pen", "150"], ["Ink", "99"]])
    assert result.lines == ("| item | price |", "| --- | --- |", "| Pen | 150 |", "| Ink | 99 |", "", "_2 rows_")
    assert result.steps == ("open", "header", "row:1", "row:2", "footer", "close")


def test_markdown_footer_is_singular_for_one_row_and_plural_for_zero() -> None:
    assert MarkdownTableExporter(["x"]).export([["1"]]).lines[-1] == "_1 row_"
    assert MarkdownTableExporter(["x"]).export([]).lines[-1] == "_0 rows_"


def test_markdown_cell_escapes_pipe_and_line_break() -> None:
    assert markdown_cell("a|b\nc") == "a\\|b<br>c"


def test_exporter_can_be_reused_and_each_export_starts_fresh() -> None:
    exporter = CsvExporter(["a"])
    first = exporter.export([["1"], ["2"]])
    second = exporter.export([["3"]])
    assert first.lines == ("a", "1", "2")
    assert second.lines == ("a", "3")
    assert second.steps == ("open", "header", "row:1", "close")


def test_row_width_mismatch_raises_and_names_the_row() -> None:
    with pytest.raises(ExportError, match="row 2"):
        CsvExporter(["a", "b"]).export([["1", "2"], ["3"]])


def test_empty_columns_and_unknown_format_are_errors() -> None:
    with pytest.raises(ExportError):
        CsvExporter([])
    with pytest.raises(ExportError):
        create_exporter("xml", ["a"])


def test_factory_maps_format_names() -> None:
    assert isinstance(create_exporter("csv", ["a"]), CsvExporter)
    assert create_exporter("csv_no_header", ["a"]).export([["1"]]).lines == ("1",)
    assert isinstance(create_exporter("markdown", ["a"]), MarkdownTableExporter)


def test_a_new_format_only_fills_in_the_steps() -> None:
    """A subclass gets the whole algorithm (validation, order, log) for free."""

    class TsvExporter(DataExporter):
        def format_row(self, row: Sequence[str]) -> str:
            return "\t".join(row)

    result = TsvExporter(["a", "b"]).export([["1", "2"]])
    assert result.lines == ("1\t2",)  # default hooks: no header, no footer
    assert result.steps == ("open", "row:1", "close")


def test_data_exporter_is_abstract() -> None:
    with pytest.raises(TypeError):
        DataExporter(["a"])  # type: ignore[abstract]
