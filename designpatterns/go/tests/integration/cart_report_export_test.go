//go:build integration

// Integration tests: cart report export.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"reflect"
	"strconv"
	"testing"

	"tutorials/designpatterns/behavioral/templatemethod"
	"tutorials/designpatterns/behavioral/visitor"
)

// Visitor totals exported through the Template Method exporters. The cart is
// priced by two visitors (tax and shipping, one amount per item); the
// per-item amounts become table rows, and the same rows go out once as CSV
// and once as a Markdown table. Neither pattern knows about the other: the
// visitors produce integers, the exporters consume strings.

var reportColumns = []string{"item", "price_cents", "tax_cents", "shipping_cents"}

// cartReportRows returns one row per item plus a TOTAL row, all cells as text.
func cartReportRows(cart *visitor.ShoppingCart) [][]string {
	tax, shipping := &visitor.TaxVisitor{}, &visitor.ShippingVisitor{}
	cart.Accept(tax)
	cart.Accept(shipping)
	taxes, ships := tax.PerItemCents(), shipping.PerItemCents()
	var rows [][]string
	var totalPrice int64
	for i, it := range cart.Items() {
		totalPrice += it.PriceCents()
		rows = append(rows, []string{it.Name(), itoa(it.PriceCents()), itoa(taxes[i]), itoa(ships[i])})
	}
	return append(rows, []string{"TOTAL", itoa(totalPrice), itoa(tax.TotalCents()), itoa(shipping.TotalCents())})
}

func itoa(v int64) string { return strconv.FormatInt(v, 10) }

func mustItem(t *testing.T, kind, name string, price, weight int64) visitor.CartItem {
	t.Helper()
	it, err := visitor.CreateItem(kind, name, price, weight)
	if err != nil {
		t.Fatal(err)
	}
	return it
}

func sampleCart(t *testing.T) *visitor.ShoppingCart {
	t.Helper()
	cart := &visitor.ShoppingCart{}
	cart.Add(mustItem(t, "book", "Dune", 1999, 400)).
		Add(mustItem(t, "electronics", "Headphones", 4999, 250)).
		Add(mustItem(t, "food", "Coffee beans", 1250, 1000))
	return cart
}

func exportWith(t *testing.T, format string, rows [][]string) templatemethod.ExportResult {
	t.Helper()
	e, err := templatemethod.NewExporter(format, reportColumns)
	if err != nil {
		t.Fatal(err)
	}
	res, err := e.Export(rows)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

func TestCartReportAsCSV(t *testing.T) {
	res := exportWith(t, "csv", cartReportRows(sampleCart(t)))
	want := []string{
		"item,price_cents,tax_cents,shipping_cents",
		"Dune,1999,0,199",
		"Headphones,4999,900,599",
		"Coffee beans,1250,63,250",
		"TOTAL,8248,963,1048",
	}
	if !reflect.DeepEqual(res.Lines, want) {
		t.Fatalf("lines = %q, want %q", res.Lines, want)
	}
}

func TestCartReportAsMarkdown(t *testing.T) {
	res := exportWith(t, "markdown", cartReportRows(sampleCart(t)))
	want := []string{
		"| item | price_cents | tax_cents | shipping_cents |",
		"| --- | --- | --- | --- |",
		"| Dune | 1999 | 0 | 199 |",
		"| Headphones | 4999 | 900 | 599 |",
		"| Coffee beans | 1250 | 63 | 250 |",
		"| TOTAL | 8248 | 963 | 1048 |",
		"",
		"_4 rows_",
	}
	if !reflect.DeepEqual(res.Lines, want) {
		t.Fatalf("lines = %q, want %q", res.Lines, want)
	}
	if got := res.Steps[len(res.Steps)-2:]; !reflect.DeepEqual(got, []string{"footer", "close"}) {
		t.Fatalf("last steps = %v", got)
	}
}

func TestCartReportItemNamesWithCommasSurviveCSV(t *testing.T) {
	cart := &visitor.ShoppingCart{}
	cart.Add(mustItem(t, "food", "Nuts, salted", 400, 200))
	res := exportWith(t, "csv_no_header", cartReportRows(cart))
	want := []string{`"Nuts, salted",400,20,150`, "TOTAL,400,20,150"}
	if !reflect.DeepEqual(res.Lines, want) {
		t.Fatalf("lines = %q, want %q", res.Lines, want)
	}
}
