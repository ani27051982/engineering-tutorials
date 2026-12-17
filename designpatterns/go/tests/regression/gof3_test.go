//go:build regression

// Regression tests: gof3.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/interpreter"
	"tutorials/designpatterns/behavioral/templatemethod"
	"tutorials/designpatterns/behavioral/visitor"
)

// isErrorMarker reports whether a raw fixture value is the string "error".
func isErrorMarker(raw json.RawMessage) bool {
	var s string
	return json.Unmarshal(raw, &s) == nil && s == errorMarker
}

func TestFixtureTemplateMethod(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string          `json:"name"`
			Format   string          `json:"format"`
			Columns  []string        `json:"columns"`
			Rows     [][]string      `json:"rows"`
			Expected json.RawMessage `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "templatemethod", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			var res templatemethod.ExportResult
			e, err := templatemethod.NewExporter(c.Format, c.Columns)
			if err == nil {
				res, err = e.Export(c.Rows)
			}
			if isErrorMarker(c.Expected) {
				if err == nil {
					t.Fatalf("expected an error, got %v", res)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			var want struct {
				Lines []string `json:"lines"`
				Steps []string `json:"steps"`
			}
			if err := json.Unmarshal(c.Expected, &want); err != nil {
				t.Fatal(err)
			}
			if !reflect.DeepEqual(res.Lines, want.Lines) || !reflect.DeepEqual(res.Steps, want.Steps) {
				t.Fatalf("got %q / %q, want %q / %q", res.Lines, res.Steps, want.Lines, want.Steps)
			}
		})
	}
}

func TestFixtureVisitor(t *testing.T) {
	var fx struct {
		TaxPercent map[string]int64 `json:"tax_percent"`
		Cases      []struct {
			Name  string `json:"name"`
			Items []struct {
				Kind   string `json:"kind"`
				Name   string `json:"name"`
				Price  int64  `json:"price_cents"`
				Weight int64  `json:"weight_grams"`
			} `json:"items"`
			Expected json.RawMessage `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "visitor", &fx)
	if !reflect.DeepEqual(fx.TaxPercent, visitor.TaxPercent) {
		t.Fatalf("tax rates %v, fixture %v", visitor.TaxPercent, fx.TaxPercent)
	}
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			cart := &visitor.ShoppingCart{}
			var err error
			for _, it := range c.Items {
				var item visitor.CartItem
				if item, err = visitor.CreateItem(it.Kind, it.Name, it.Price, it.Weight); err != nil {
					break
				}
				cart.Add(item)
			}
			if isErrorMarker(c.Expected) {
				if !errors.Is(err, visitor.ErrInvalidItem) {
					t.Fatalf("expected ErrInvalidItem, got %v", err)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			var want struct {
				Tax         []int64 `json:"tax_cents"`
				TaxTotal    int64   `json:"tax_total_cents"`
				Ship        []int64 `json:"shipping_cents"`
				ShipTotal   int64   `json:"shipping_total_cents"`
				WeightTotal int64   `json:"weight_total_grams"`
			}
			if err := json.Unmarshal(c.Expected, &want); err != nil {
				t.Fatal(err)
			}
			tax, ship, weight := &visitor.TaxVisitor{}, &visitor.ShippingVisitor{}, &visitor.WeightVisitor{}
			cart.Accept(tax)
			cart.Accept(ship)
			cart.Accept(weight)
			got := []any{tax.PerItemCents(), tax.TotalCents(), ship.PerItemCents(), ship.TotalCents(), weight.TotalGrams()}
			exp := []any{append([]int64{}, want.Tax...), want.TaxTotal, append([]int64{}, want.Ship...), want.ShipTotal, want.WeightTotal}
			if !reflect.DeepEqual(got, exp) {
				t.Fatalf("got %v, want %v", got, exp)
			}
		})
	}
}

func TestFixtureInterpreter(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name      string            `json:"name"`
			Variables map[string]int64  `json:"variables"`
			Inputs    []string          `json:"inputs"`
			Expected  []json.RawMessage `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "interpreter", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			for i, src := range c.Inputs {
				tree, err := interpreter.Parse(src)
				if isErrorMarker(c.Expected[i]) {
					if !errors.Is(err, interpreter.ErrSyntax) {
						t.Errorf("Parse(%q): want ErrSyntax, got %v", src, err)
					}
					continue
				}
				if err != nil {
					t.Errorf("Parse(%q): %v", src, err)
					continue
				}
				var want struct {
					Canonical string          `json:"canonical"`
					Value     json.RawMessage `json:"value"`
				}
				if err := json.Unmarshal(c.Expected[i], &want); err != nil {
					t.Fatal(err)
				}
				if tree.String() != want.Canonical {
					t.Errorf("String(%q) = %q, want %q", src, tree.String(), want.Canonical)
				}
				// Parsing the canonical text again must give the same tree.
				if again, err := interpreter.Parse(want.Canonical); err != nil || !reflect.DeepEqual(again, tree) {
					t.Errorf("round trip of %q: %v %v", want.Canonical, again, err)
				}
				value, err := tree.Eval(c.Variables)
				if isErrorMarker(want.Value) {
					if err == nil {
						t.Errorf("Eval(%q) = %d, want an error", src, value)
					}
					continue
				}
				var wantValue int64
				if err := json.Unmarshal(want.Value, &wantValue); err != nil {
					t.Fatal(err)
				}
				if err != nil || value != wantValue {
					t.Errorf("Eval(%q) = %d (%v), want %d", src, value, err, wantValue)
				}
			}
		})
	}
}
