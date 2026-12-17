// Unit tests for templatemethod.go in the templatemethod package.
//
// Author: Animesh Kumar Dubey

package templatemethod_test

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	"tutorials/designpatterns/behavioral/templatemethod"
)

func mustExport(t *testing.T, e *templatemethod.DataExporter, err error, rows [][]string) templatemethod.ExportResult {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
	res, err := e.Export(rows)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

func eq(t *testing.T, got, want any) {
	t.Helper()
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %#v, want %#v", got, want)
	}
}

func TestCSVWritesHeaderThenRowsInTemplateOrder(t *testing.T) {
	e, err := templatemethod.NewCSVExporter([]string{"sku", "qty"}, true)
	res := mustExport(t, e, err, [][]string{{"A1", "3"}, {"B2", "10"}})
	eq(t, res.Lines, []string{"sku,qty", "A1,3", "B2,10"})
	eq(t, res.Steps, []string{"open", "header", "row:1", "row:2", "close"})
}

func TestCSVWithoutHeaderSkipsTheHookStep(t *testing.T) {
	e, err := templatemethod.NewCSVExporter([]string{"a"}, false)
	res := mustExport(t, e, err, [][]string{{"1"}})
	eq(t, res.Lines, []string{"1"})
	eq(t, res.Steps, []string{"open", "row:1", "close"})
}

func TestCSVFieldQuoting(t *testing.T) {
	cases := map[string]string{
		"plain": "plain", "": "", " padded ": " padded ", "a,b": `"a,b"`,
		`say "hi"`: `"say ""hi"""`, "two\nlines": "\"two\nlines\"", "cr\rhere": "\"cr\rhere\"",
	}
	for in, want := range cases {
		if got := templatemethod.CSVField(in); got != want {
			t.Errorf("CSVField(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestMarkdownHeaderSeparatorRowsAndFooter(t *testing.T) {
	e, err := templatemethod.NewMarkdownTableExporter([]string{"item", "price"})
	res := mustExport(t, e, err, [][]string{{"Pen", "150"}, {"Ink", "99"}})
	eq(t, res.Lines, []string{"| item | price |", "| --- | --- |", "| Pen | 150 |", "| Ink | 99 |", "", "_2 rows_"})
	eq(t, res.Steps, []string{"open", "header", "row:1", "row:2", "footer", "close"})
}

func TestMarkdownFooterSingularAndPlural(t *testing.T) {
	e, err := templatemethod.NewMarkdownTableExporter([]string{"x"})
	one := mustExport(t, e, err, [][]string{{"1"}})
	zero := mustExport(t, e, err, nil)
	eq(t, one.Lines[len(one.Lines)-1], "_1 row_")
	eq(t, zero.Lines[len(zero.Lines)-1], "_0 rows_")
}

func TestMarkdownCellEscapesPipeAndLineBreak(t *testing.T) {
	eq(t, templatemethod.MarkdownCell("a|b\nc"), `a\|b<br>c`)
}

func TestExporterIsReusable(t *testing.T) {
	e, err := templatemethod.NewCSVExporter([]string{"a"}, true)
	mustExport(t, e, err, [][]string{{"1"}, {"2"}})
	second := mustExport(t, e, err, [][]string{{"3"}})
	eq(t, second.Lines, []string{"a", "3"})
	eq(t, second.Steps, []string{"open", "header", "row:1", "close"})
}

func TestErrors(t *testing.T) {
	e, _ := templatemethod.NewCSVExporter([]string{"a", "b"}, true)
	_, err := e.Export([][]string{{"1", "2"}, {"3"}})
	if !errors.Is(err, templatemethod.ErrRowWidth) || !strings.Contains(err.Error(), "row 2") {
		t.Fatalf("row width: err = %v", err)
	}
	if _, err := templatemethod.NewCSVExporter(nil, true); !errors.Is(err, templatemethod.ErrNoColumns) {
		t.Fatalf("no columns: err = %v", err)
	}
	if _, err := templatemethod.NewExporter("xml", []string{"a"}); !errors.Is(err, templatemethod.ErrUnknownFormat) {
		t.Fatalf("unknown format: err = %v", err)
	}
}

func TestFactoryMapsFormatNames(t *testing.T) {
	e, err := templatemethod.NewExporter("csv_no_header", []string{"a"})
	eq(t, mustExport(t, e, err, [][]string{{"1"}}).Lines, []string{"1"})
	e, err = templatemethod.NewExporter("markdown", []string{"a"})
	eq(t, mustExport(t, e, err, nil).Steps, []string{"open", "header", "footer", "close"})
}

// tsvFormat is a format added in the test: it only supplies FormatRow and
// inherits the empty hooks from BaseFormat.
type tsvFormat struct{ templatemethod.BaseFormat }

func (tsvFormat) FormatRow(row []string) string { return strings.Join(row, "\t") }

func TestANewFormatOnlyFillsInTheSteps(t *testing.T) {
	e, err := templatemethod.NewDataExporter([]string{"a", "b"}, tsvFormat{})
	res := mustExport(t, e, err, [][]string{{"1", "2"}})
	eq(t, res.Lines, []string{"1\t2"})
	eq(t, res.Steps, []string{"open", "row:1", "close"})
}

func TestColumnsIsACopy(t *testing.T) {
	cols := []string{"a"}
	e, _ := templatemethod.NewCSVExporter(cols, true)
	cols[0] = "changed"
	e.Columns()[0] = "changed too"
	eq(t, e.Columns(), []string{"a"})
}
