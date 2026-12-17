// Package templatemethod shows the Template Method pattern with a data
// exporter. DataExporter.Export is the template: it fixes the order of the
// steps once, for every format:
//
//	check rows -> open -> header hook -> FormatRow per row -> footer hook -> close
//
// Go has no inheritance, so the classic "abstract class with abstract and
// hook methods" becomes a struct that owns the algorithm (DataExporter) plus
// an interface for the steps (ExportFormat). Default hooks come from
// embedding BaseFormat, Go's way of inheriting a default implementation.
// Because Export is a method of DataExporter and not of the format, no format
// can reorder or skip the steps.
//
// Every step that runs is logged in ExportResult.Steps; a hook that returns
// no lines counts as skipped and is not logged. Results match
// fixtures/regression/templatemethod.json.
//
// Author: Animesh Kumar Dubey
package templatemethod

import (
	"errors"
	"fmt"
	"strings"
)

// Sentinel errors.
var (
	ErrNoColumns     = errors.New("templatemethod: at least one column is required")
	ErrRowWidth      = errors.New("templatemethod: row width does not match the columns")
	ErrUnknownFormat = errors.New("templatemethod: unknown export format")
)

// ExportFormat holds the steps a format fills in. FormatRow is the primitive
// operation; HeaderLines and FooterLines are hooks (embed BaseFormat to get
// the "write nothing" defaults).
type ExportFormat interface {
	HeaderLines(columns []string) []string
	FormatRow(row []string) string
	FooterLines(rowCount int) []string
}

// BaseFormat provides the default hooks: no header, no footer. Embed it in a
// format that only needs FormatRow.
type BaseFormat struct{}

// HeaderLines returns nil: the header step is skipped.
func (BaseFormat) HeaderLines([]string) []string { return nil }

// FooterLines returns nil: the footer step is skipped.
func (BaseFormat) FooterLines(int) []string { return nil }

// ExportResult is what one Export call produced.
type ExportResult struct {
	Lines []string // output lines, in order
	Steps []string // steps that ran: open, header, row:1, ..., footer, close
}

// DataExporter owns the algorithm and delegates the steps to its format.
type DataExporter struct {
	columns []string
	format  ExportFormat
}

// NewDataExporter returns an exporter for columns written in format. It
// fails with ErrNoColumns when columns is empty.
func NewDataExporter(columns []string, format ExportFormat) (*DataExporter, error) {
	if len(columns) == 0 {
		return nil, ErrNoColumns
	}
	return &DataExporter{columns: append([]string(nil), columns...), format: format}, nil
}

// Columns returns a copy of the column names.
func (e *DataExporter) Columns() []string { return append([]string(nil), e.columns...) }

// Export runs the template. Every row is checked before "open", so a row of
// the wrong width (ErrRowWidth) writes nothing at all. Each call starts a
// fresh result, so an exporter can be reused.
func (e *DataExporter) Export(rows [][]string) (ExportResult, error) {
	for i, row := range rows {
		if len(row) != len(e.columns) {
			return ExportResult{}, fmt.Errorf("%w: row %d has %d cells, expected %d", ErrRowWidth, i+1, len(row), len(e.columns))
		}
	}
	lines := []string{}
	steps := []string{}
	steps = open(steps)
	if header := e.format.HeaderLines(e.Columns()); len(header) > 0 { // an empty hook is a skipped step
		steps = append(steps, "header")
		lines = append(lines, header...)
	}
	for i, row := range rows {
		steps = append(steps, fmt.Sprintf("row:%d", i+1))
		lines = append(lines, e.format.FormatRow(row))
	}
	if footer := e.format.FooterLines(len(rows)); len(footer) > 0 {
		steps = append(steps, "footer")
		lines = append(lines, footer...)
	}
	steps = closeExport(steps)
	return ExportResult{Lines: lines, Steps: steps}, nil
}

// The fixed steps are unexported functions: a real exporter would open and
// close a file here, and no format may change them.
func open(steps []string) []string        { return append(steps, "open") }
func closeExport(steps []string) []string { return append(steps, "close") }

// CSVField quotes a value the RFC 4180 way when it contains a comma, a double
// quote, CR or LF, doubling the quotes inside: say "hi" -> "say ""hi""".
func CSVField(value string) string {
	if strings.ContainsAny(value, ",\"\r\n") {
		return `"` + strings.ReplaceAll(value, `"`, `""`) + `"`
	}
	return value
}

// CSVFormat writes comma-separated values with an optional header line and
// no footer.
type CSVFormat struct {
	BaseFormat
	IncludeHeader bool
}

// HeaderLines returns the columns as one CSV line, unless IncludeHeader is false.
func (f CSVFormat) HeaderLines(columns []string) []string {
	if !f.IncludeHeader {
		return nil
	}
	return []string{f.FormatRow(columns)}
}

// FormatRow joins the quoted fields with commas.
func (CSVFormat) FormatRow(row []string) string {
	fields := make([]string, len(row))
	for i, v := range row {
		fields[i] = CSVField(v)
	}
	return strings.Join(fields, ",")
}

// NewCSVExporter returns a CSV exporter; includeHeader false skips the header hook.
func NewCSVExporter(columns []string, includeHeader bool) (*DataExporter, error) {
	return NewDataExporter(columns, CSVFormat{IncludeHeader: includeHeader})
}

// MarkdownCell escapes a table cell: "|" becomes "\|" and a line break "<br>".
func MarkdownCell(value string) string {
	return strings.ReplaceAll(strings.ReplaceAll(value, "|", `\|`), "\n", "<br>")
}

// MarkdownTableFormat writes a GitHub-style table with a row-count footer.
type MarkdownTableFormat struct{ BaseFormat }

func markdownLine(cells []string) string {
	escaped := make([]string, len(cells))
	for i, c := range cells {
		escaped[i] = MarkdownCell(c)
	}
	return "| " + strings.Join(escaped, " | ") + " |"
}

// HeaderLines returns the column line and the "| --- |" separator.
func (MarkdownTableFormat) HeaderLines(columns []string) []string {
	sep := make([]string, len(columns))
	for i := range sep {
		sep[i] = "---"
	}
	return []string{markdownLine(columns), "| " + strings.Join(sep, " | ") + " |"}
}

// FormatRow returns one table line.
func (MarkdownTableFormat) FormatRow(row []string) string { return markdownLine(row) }

// FooterLines returns a blank line and "_N rows_" ("_1 row_" for one). The
// blank line ends the table: in GitHub Markdown a text line right under a
// table is read as one more row.
func (MarkdownTableFormat) FooterLines(rowCount int) []string {
	unit := "rows"
	if rowCount == 1 {
		unit = "row"
	}
	return []string{"", fmt.Sprintf("_%d %s_", rowCount, unit)}
}

// NewMarkdownTableExporter returns a Markdown table exporter.
func NewMarkdownTableExporter(columns []string) (*DataExporter, error) {
	return NewDataExporter(columns, MarkdownTableFormat{})
}

// NewExporter builds an exporter by format name: "csv", "csv_no_header" or
// "markdown". Unknown names fail with ErrUnknownFormat.
func NewExporter(format string, columns []string) (*DataExporter, error) {
	switch format {
	case "csv":
		return NewCSVExporter(columns, true)
	case "csv_no_header":
		return NewCSVExporter(columns, false)
	case "markdown":
		return NewMarkdownTableExporter(columns)
	}
	return nil, fmt.Errorf("%w: %q", ErrUnknownFormat, format)
}
