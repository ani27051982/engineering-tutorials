//go:build regression

// Regression tests: gof3 bugs.
//
// Author: Animesh Kumar Dubey

package regression

// Named regressions for Template Method, Visitor and Interpreter: each test
// name says which bug it guards against.

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/interpreter"
	"tutorials/designpatterns/behavioral/templatemethod"
	"tutorials/designpatterns/behavioral/visitor"
)

// Bug: wrapping a CSV value in quotes without doubling the inner ones ends
// the field early.
func TestRegressionCSVQuoteInsideValueIsDoubled(t *testing.T) {
	e, _ := templatemethod.NewCSVExporter([]string{"q"}, false)
	res, err := e.Export([][]string{{`5" disk`}})
	if err != nil || !reflect.DeepEqual(res.Lines, []string{`"5"" disk"`}) {
		t.Fatalf("lines = %q (%v)", res.Lines, err)
	}
}

// spyFormat records every step the template calls on it.
type spyFormat struct{ calls *[]string }

func (s spyFormat) HeaderLines([]string) []string {
	*s.calls = append(*s.calls, "header")
	return []string{"h"}
}
func (s spyFormat) FormatRow([]string) string { *s.calls = append(*s.calls, "row"); return "r" }
func (s spyFormat) FooterLines(int) []string  { *s.calls = append(*s.calls, "footer"); return nil }

// Bug: validating inside the row loop wrote the header and the first rows,
// then failed on the bad row.
func TestRegressionRowWidthMismatchFailsBeforeOpen(t *testing.T) {
	var calls []string
	e, _ := templatemethod.NewDataExporter([]string{"a", "b"}, spyFormat{calls: &calls})
	if _, err := e.Export([][]string{{"1", "2"}, {"3"}}); !errors.Is(err, templatemethod.ErrRowWidth) {
		t.Fatalf("err = %v", err)
	}
	if len(calls) != 0 {
		t.Fatalf("steps ran before the check: %v", calls)
	}
}

// Bug: summing exact taxes and rounding once gave 1 cent for two 10-cent
// food items instead of 1 + 1 = 2.
func TestRegressionTaxIsRoundedPerItemNotOnTotal(t *testing.T) {
	gum, _ := visitor.NewFood("Gum", 10, 5)
	mint, _ := visitor.NewFood("Mint", 10, 5)
	cart := &visitor.ShoppingCart{}
	tax := &visitor.TaxVisitor{}
	cart.Add(gum).Add(mint).Accept(tax)
	if tax.TotalCents() != 2 {
		t.Fatalf("total = %d, want 2", tax.TotalCents())
	}
}

// Bug: right recursion (term ("-" expression)?) made 10 - 3 - 2 equal 9.
func TestRegressionSubtractionIsLeftAssociative(t *testing.T) {
	tree, err := interpreter.Parse("10 - 3 - 2")
	if err != nil || tree.String() != "((10 - 3) - 2)" {
		t.Fatalf("tree = %v (%v)", tree, err)
	}
	if v, _ := interpreter.Evaluate("10 - 3 - 2", nil); v != 5 {
		t.Fatalf("10 - 3 - 2 = %d", v)
	}
	if v, _ := interpreter.Evaluate("64 / 4 / 2", nil); v != 8 {
		t.Fatalf("64 / 4 / 2 = %d", v)
	}
}

// Bug: a floor division (as Python's //) gave -4 for -7 / 2; every language
// of the lesson must truncate toward zero.
func TestRegressionDivisionTruncatesTowardZeroNotFloor(t *testing.T) {
	for src, want := range map[string]int64{"-7 / 2": -3, "7 / -2": -3, "-7 / -2": 3} {
		if v, err := interpreter.Evaluate(src, nil); err != nil || v != want {
			t.Fatalf("%s = %d (%v), want %d", src, v, err, want)
		}
	}
}
