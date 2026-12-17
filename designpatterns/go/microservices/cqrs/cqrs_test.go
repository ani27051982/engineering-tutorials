// Unit tests for cqrs.go in the cqrs package.
//
// Author: Animesh Kumar Dubey

package cqrs_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/cqrs"
)

func setup() (*cqrs.CatalogWriteModel, *cqrs.ProductListView, *cqrs.CatalogProjector) {
	w := cqrs.NewCatalogWriteModel()
	v := cqrs.NewProductListView()
	return w, v, cqrs.NewCatalogProjector(w, v)
}

func must(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func TestCommandsRecordEventsWithPositions(t *testing.T) {
	w, _, _ := setup()
	must(t, w.CreateProduct("p1", "Mug", "kitchen", 1200))
	must(t, w.ChangePrice("p1", 999))
	must(t, w.AdjustStock("p1", 4))
	want := []cqrs.CatalogEvent{
		cqrs.ProductCreated{Position: 1, SKU: "p1", Name: "Mug", Category: "kitchen", PriceCents: 1200},
		cqrs.PriceChanged{Position: 2, SKU: "p1", PriceCents: 999},
		cqrs.StockAdjusted{Position: 3, SKU: "p1", Delta: 4, Quantity: 4},
	}
	if got := w.EventsAfter(0); !reflect.DeepEqual(got, want) {
		t.Fatalf("events = %+v", got)
	}
	if len(w.EventsAfter(2)) != 1 || len(w.EventsAfter(3)) != 0 || w.LastPosition() != 3 {
		t.Fatal("EventsAfter / LastPosition wrong")
	}
}

func TestReadSideIsStaleUntilProjected(t *testing.T) {
	w, v, p := setup()
	must(t, w.CreateProduct("p1", "Mug", "kitchen", 1200))
	if len(v.ListCategory("kitchen")) != 0 || p.Lag() != 1 {
		t.Fatal("view changed before projection")
	}
	if n := p.Project(); n != 1 {
		t.Fatalf("applied %d", n)
	}
	want := []cqrs.ProductRow{{SKU: "p1", Name: "Mug", PriceCents: 1200, InStock: false}}
	if got := v.ListCategory("kitchen"); !reflect.DeepEqual(got, want) {
		t.Fatalf("rows = %+v", got)
	}
	must(t, w.AdjustStock("p1", 2))
	if v.ListCategory("kitchen")[0].InStock {
		t.Fatal("stock visible before projection")
	}
	p.Project()
	if !v.ListCategory("kitchen")[0].InStock || p.Lag() != 0 {
		t.Fatal("stock not projected")
	}
}

func TestRowsAreSortedBySkuAndCategoriesAreSorted(t *testing.T) {
	w, v, p := setup()
	must(t, w.CreateProduct("b2", "Pan", "kitchen", 2500))
	must(t, w.CreateProduct("a1", "Lamp", "living", 4000))
	must(t, w.CreateProduct("a3", "Bowl", "kitchen", 800))
	p.Project()
	rows := v.ListCategory("kitchen")
	if len(rows) != 2 || rows[0].SKU != "a3" || rows[1].SKU != "b2" {
		t.Fatalf("rows = %+v", rows)
	}
	if got := v.Categories(); !reflect.DeepEqual(got, []string{"kitchen", "living"}) {
		t.Fatalf("categories = %v", got)
	}
	if len(v.ListCategory("garden")) != 0 {
		t.Fatal("unknown category not empty")
	}
}

func TestCommandValidation(t *testing.T) {
	w, _, _ := setup()
	for _, c := range []struct {
		sku, name, category string
		price               int
	}{{"", "Mug", "k", 1}, {"p1", "", "k", 1}, {"p1", "Mug", "", 1}, {"p1", "Mug", "k", 0}, {"p1", "Mug", "k", -5}} {
		if err := w.CreateProduct(c.sku, c.name, c.category, c.price); !errors.Is(err, cqrs.ErrCommandRejected) {
			t.Fatalf("%+v: %v", c, err)
		}
	}
	must(t, w.CreateProduct("p1", "Mug", "k", 100))
	for name, err := range map[string]error{
		"duplicate sku":     w.CreateProduct("p1", "Cup", "k", 100),
		"unknown price sku": w.ChangePrice("p9", 100),
		"zero price":        w.ChangePrice("p1", 0),
		"unknown stock sku": w.AdjustStock("p9", 1),
		"zero delta":        w.AdjustStock("p1", 0),
		"below zero":        w.AdjustStock("p1", -1),
	} {
		if !errors.Is(err, cqrs.ErrCommandRejected) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if w.LastPosition() != 1 {
		t.Fatalf("rejected commands recorded events: %d", w.LastPosition())
	}
}

func TestStockDownToZeroAndSamePrice(t *testing.T) {
	w, _, _ := setup()
	must(t, w.CreateProduct("p1", "Mug", "k", 100))
	must(t, w.ChangePrice("p1", 100)) // same price is accepted and recorded
	must(t, w.AdjustStock("p1", 3))
	must(t, w.AdjustStock("p1", -3))
	events := w.EventsAfter(0)
	if last := events[len(events)-1].(cqrs.StockAdjusted); last.Quantity != 0 || len(events) != 4 {
		t.Fatalf("events = %+v", events)
	}
}

func TestViewCanBeRebuiltFromScratch(t *testing.T) {
	w, v, p := setup()
	must(t, w.CreateProduct("p1", "Mug", "k", 100))
	must(t, w.ChangePrice("p1", 150))
	p.Project()
	fresh := cqrs.NewProductListView()
	if n := cqrs.NewCatalogProjector(w, fresh).Project(); n != 2 {
		t.Fatalf("applied %d", n)
	}
	if !reflect.DeepEqual(fresh.ListCategory("k"), v.ListCategory("k")) {
		t.Fatal("rebuilt view differs")
	}
}
