"""Template Method: one fixed export algorithm, format-specific steps in subclasses.

``DataExporter.export`` is the *template method*. It decides the order of the
steps once, for every format::

    check rows -> open -> header hook -> one format_row per row -> footer hook -> close

Subclasses never override ``export``; they fill in the steps:

* ``format_row`` is a *primitive operation*: abstract, every format must say
  how a row looks.
* ``header_lines`` and ``footer_lines`` are *hooks*: they have a default
  (write nothing), and a subclass overrides one only when its format needs it.

Every step that runs is recorded in ``ExportResult.steps``, so a test (or a
learner) can see that the order really is fixed. A hook that returns no lines
counts as skipped and is not recorded. Results match
``fixtures/regression/templatemethod.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from collections.abc import Sequence
from dataclasses import dataclass


class ExportError(ValueError):
    """Raised for bad columns, a row of the wrong width or an unknown format."""


@dataclass(frozen=True)
class ExportResult:
    """What one ``export`` call produced: the output lines and the steps it ran."""

    lines: tuple[str, ...]
    steps: tuple[str, ...]


class DataExporter(ABC):
    """Abstract exporter: owns the algorithm, leaves the format to subclasses."""

    def __init__(self, columns: Sequence[str]) -> None:
        """Store the column names.

        Raises:
            ExportError: if ``columns`` is empty.
        """
        if not columns:
            raise ExportError("at least one column is required")
        self._columns = tuple(columns)

    @property
    def columns(self) -> tuple[str, ...]:
        """The column names, in order."""
        return self._columns

    def export(self, rows: Sequence[Sequence[str]]) -> ExportResult:
        """Run the template: the one method callers use and subclasses must not override.

        Raises:
            ExportError: if a row's width differs from the number of columns.
                Every row is checked before ``open``, so a failed export
                writes nothing at all (no half-written file).
        """
        for index, row in enumerate(rows, start=1):
            if len(row) != len(self._columns):
                raise ExportError(f"row {index} has {len(row)} cells, expected {len(self._columns)}")
        lines: list[str] = []
        steps: list[str] = []
        self._open(steps)
        header = self.header_lines(self._columns)
        if header:  # an empty hook is a skipped step
            steps.append("header")
            lines.extend(header)
        for number, row in enumerate(rows, start=1):
            steps.append(f"row:{number}")
            lines.append(self.format_row(row))
        footer = self.footer_lines(len(rows))
        if footer:
            steps.append("footer")
            lines.extend(footer)
        self._close(steps)
        return ExportResult(tuple(lines), tuple(steps))

    # Fixed steps. A real exporter would open and close a file or stream here;
    # they are private because no format should change them.
    def _open(self, steps: list[str]) -> None:
        steps.append("open")

    def _close(self, steps: list[str]) -> None:
        steps.append("close")

    def header_lines(self, columns: Sequence[str]) -> list[str]:
        """Hook: lines written before the rows. Default: none (step skipped)."""
        return []

    def footer_lines(self, row_count: int) -> list[str]:
        """Hook: lines written after the rows. Default: none (step skipped)."""
        return []

    @abstractmethod
    def format_row(self, row: Sequence[str]) -> str:
        """Primitive operation: one row as one output line."""


def csv_field(value: str) -> str:
    """Quote ``value`` the RFC 4180 way when it contains a comma, a double quote, CR or LF.

    Inside a quoted field every double quote is doubled: the value ``a"b``
    is written as the field ``"a""b"``.
    """
    if any(ch in value for ch in ',"\r\n'):
        return '"' + value.replace('"', '""') + '"'
    return value


class CsvExporter(DataExporter):
    """Comma-separated values with an optional header line and no footer."""

    def __init__(self, columns: Sequence[str], include_header: bool = True) -> None:
        """Create a CSV exporter; ``include_header=False`` skips the header hook."""
        super().__init__(columns)
        self.include_header = include_header

    def header_lines(self, columns: Sequence[str]) -> list[str]:
        """The column names as one CSV line, unless the header is switched off."""
        return [self.format_row(columns)] if self.include_header else []

    def format_row(self, row: Sequence[str]) -> str:
        """Join the quoted fields with commas."""
        return ",".join(csv_field(value) for value in row)


def markdown_cell(value: str) -> str:
    """Escape a table cell: ``|`` -> ``\\|`` and a line break -> ``<br>``."""
    return value.replace("|", "\\|").replace("\n", "<br>")


class MarkdownTableExporter(DataExporter):
    """A GitHub-style Markdown table with a separator line and a row-count footer."""

    def _line(self, cells: Sequence[str]) -> str:
        return "| " + " | ".join(markdown_cell(cell) for cell in cells) + " |"

    def header_lines(self, columns: Sequence[str]) -> list[str]:
        """The column line and the ``| --- |`` separator."""
        return [self._line(columns), "| " + " | ".join("---" for _ in columns) + " |"]

    def format_row(self, row: Sequence[str]) -> str:
        """One table line."""
        return self._line(row)

    def footer_lines(self, row_count: int) -> list[str]:
        """A blank line, then ``_<n> rows_`` (``_1 row_`` for one).

        The blank line ends the table: in GitHub Markdown a text line directly
        under a table is read as one more row.
        """
        return ["", f"_{row_count} row{'' if row_count == 1 else 's'}_"]


def create_exporter(fmt: str, columns: Sequence[str]) -> DataExporter:
    """Build an exporter by format name: ``csv``, ``csv_no_header`` or ``markdown``.

    Raises:
        ExportError: for an unknown format or empty columns.
    """
    if fmt == "csv":
        return CsvExporter(columns)
    if fmt == "csv_no_header":
        return CsvExporter(columns, include_header=False)
    if fmt == "markdown":
        return MarkdownTableExporter(columns)
    raise ExportError(f"unknown export format {fmt!r}")


def main() -> None:
    """Demo: the same rows through the CSV and Markdown exporters, and the steps the template ran.

    Run from ``designpatterns/python``::

        python3 -m behavioral.templatemethod.exporter
    """
    print("== Template Method (exporters) ==")
    columns = ["sku", "name"]
    rows = [["b-1", "Clean Code"], ["b-2", 'Say "hi", world']]
    for fmt in ("csv", "csv_no_header", "markdown"):
        result = create_exporter(fmt, columns).export(rows)
        print(f"{fmt} steps -> {list(result.steps)}")
        for line in result.lines:
            print(f"  {line}")
    # No rows still runs the fixed skeleton: open, hooks, close.
    print(f"markdown with no rows (edge case) -> {list(MarkdownTableExporter(columns).export([]).lines)}")
    try:
        CsvExporter(columns).export([["b-3"]])
    except ExportError as exc:
        print(f"export a row with 1 cell -> error: {exc} (nothing written)")
    try:
        create_exporter("xml", columns)
    except ExportError as exc:
        print(f"create_exporter('xml') -> error: {exc}")


if __name__ == "__main__":
    main()
