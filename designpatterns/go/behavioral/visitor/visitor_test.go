// Unit tests for visitor.go in the visitor package.
//
// Author: Animesh Kumar Dubey

package visitor_test

import (
	"errors"
	"math"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/visitor"
)

// must unwraps a constructor result; Go only lets a multi-value call be the
// whole argument list, so the helper panics instead of taking *testing.T.
func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}

func eq(t *testing.T, got, want any) {
	t.Helper()
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %#v, want %#v", got, want)
	}
}

// recordingVisitor records which Visit method ran, to prove the double dispatch.
type recordingVisitor struct{ calls []string }

func (r *recordingVisitor) VisitBook(b visitor.Book) { r.calls = append(r.calls, "book:"+b.Name()) }
func (r *recordingVisitor) VisitElectronics(e visitor.Electronics) {
	r.calls = append(r.calls, "electronics:"+e.Name())
}
func (r *recordingVisitor) VisitFood(f visitor.Food) { r.calls = append(r.calls, "food:"+f.Name()) }

func sampleCart(t *testing.T) *visitor.ShoppingCart {
	c := &visitor.ShoppingCart{}
	return c.Add(must(visitor.NewBook("Dune", 1999, 400))).
		Add(must(visitor.NewElectronics("Headphones", 4999, 250))).
		Add(must(visitor.NewFood("Coffee", 1250, 1000)))
}

func TestAcceptCallsTheMethodForTheItemsOwnKindInCartOrder(t *testing.T) {
	v := &recordingVisitor{}
	sampleCart(t).Accept(v)
	eq(t, v.calls, []string{"book:Dune", "electronics:Headphones", "food:Coffee"})
}

func TestTaxRatesPerKindAndTotal(t *testing.T) {
	tax := &visitor.TaxVisitor{}
	sampleCart(t).Accept(tax)
	eq(t, tax.PerItemCents(), []int64{0, 900, 63}) // 899.82 -> 900, 62.5 -> 63
	eq(t, tax.TotalCents(), int64(963))
}

func TestTaxRoundsHalfUp(t *testing.T) {
	tax := &visitor.TaxVisitor{}
	c := &visitor.ShoppingCart{}
	c.Add(must(visitor.NewElectronics("Cable", 250, 1))).Add(must(visitor.NewFood("Gum", 10, 1))).
		Add(must(visitor.NewFood("Bit", 9, 1))).Accept(tax)
	eq(t, tax.PerItemCents(), []int64{45, 1, 0})
}

func TestShippingBoundaries(t *testing.T) {
	cases := []struct {
		kind   string
		weight int64
		want   int64
	}{
		{"book", 500, 199}, {"book", 501, 399},
		{"electronics", 0, 499}, {"electronics", 1, 599}, {"electronics", 1000, 599}, {"electronics", 1001, 699},
		{"food", 0, 150}, {"food", 600, 150}, {"food", 601, 175},
	}
	for _, c := range cases {
		s := &visitor.ShippingVisitor{}
		must(visitor.CreateItem(c.kind, "x", 1, c.weight)).Accept(s)
		if got := s.PerItemCents(); !reflect.DeepEqual(got, []int64{c.want}) {
			t.Errorf("%s %d g: got %v, want %d", c.kind, c.weight, got, c.want)
		}
	}
}

func TestWeightVisitorIsANewOperationWithoutTouchingItems(t *testing.T) {
	w := &visitor.WeightVisitor{}
	sampleCart(t).Accept(w)
	eq(t, w.TotalGrams(), int64(1650))
}

func TestEmptyCart(t *testing.T) {
	tax, ship := &visitor.TaxVisitor{}, &visitor.ShippingVisitor{}
	c := &visitor.ShoppingCart{}
	c.Accept(tax)
	c.Accept(ship)
	eq(t, tax.PerItemCents(), []int64{})
	eq(t, tax.TotalCents()+ship.TotalCents(), int64(0))
}

func TestItemsIsACopy(t *testing.T) {
	c := sampleCart(t)
	c.Items()[0] = nil
	eq(t, c.Items()[0].Name(), "Dune")
}

func TestInvalidItems(t *testing.T) {
	bad := []struct {
		kind, name    string
		price, weight int64
	}{{"book", "", 1, 1}, {"food", "x", -1, 1}, {"electronics", "x", 1, -1}, {"toy", "Ball", 1, 1}}
	for _, b := range bad {
		it, err := visitor.CreateItem(b.kind, b.name, b.price, b.weight)
		if !errors.Is(err, visitor.ErrInvalidItem) || it != nil {
			t.Errorf("%v: item %v, err %v", b, it, err)
		}
	}
}

func TestCreateItemBuildsTheRightType(t *testing.T) {
	it := must(visitor.CreateItem("food", "Tea", 300, 100))
	if _, ok := it.(visitor.Food); !ok {
		t.Fatalf("got %T", it)
	}
}

func TestLargestPriceAndWeightDoNotOverflow(t *testing.T) {
	// price * 18 would wrap around to a wrong, possibly negative tax.
	tax, shipping := &visitor.TaxVisitor{}, &visitor.ShippingVisitor{}
	yacht := must(visitor.NewElectronics("Yacht", math.MaxInt64, math.MaxInt64))
	yacht.Accept(tax)
	yacht.Accept(shipping)
	eq(t, tax.PerItemCents(), []int64{1_660_206_966_633_859_645})
	eq(t, shipping.PerItemCents(), []int64{922_337_203_685_478_099})
}
