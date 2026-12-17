// Unit tests for backendforfrontend.go in the backendforfrontend package.
//
// Author: Animesh Kumar Dubey

package backendforfrontend_test

import (
	"encoding/json"
	"errors"
	"reflect"
	"strings"
	"testing"

	bff "tutorials/designpatterns/microservices/backendforfrontend"
)

func catalog() *bff.Catalog {
	return bff.NewCatalog([]bff.Product{
		{ID: "p1", Name: "Trail Shoe", Description: "Grippy", PriceCents: 8999, ImageURL: "https://img/p1.jpg", Category: "shoes", Stock: 3, WeightGrams: 640},
		{ID: "p2", Name: "Road Shoe", Description: "Light", PriceCents: 7999, ImageURL: "https://img/p2.jpg", Category: "shoes", Stock: 0, WeightGrams: 520},
		{ID: "p3", Name: "Rain Jacket", Description: "Dry", PriceCents: 12000, ImageURL: "https://img/p3.jpg", Category: "jackets", Stock: 5, WeightGrams: 400},
		{ID: "p4", Name: "Hiking Boot", Description: "Stiff", PriceCents: 15000, ImageURL: "https://img/p4.jpg", Category: "shoes", Stock: 1, WeightGrams: 900},
		{ID: "p5", Name: "Wool Socks", Description: "Warm", PriceCents: 1800, ImageURL: "https://img/p5.jpg", Category: "socks", Stock: 9, WeightGrams: 80},
	})
}

func mobile(t *testing.T, size int) *bff.MobileBFF {
	t.Helper()
	m, err := bff.NewMobileBFF(catalog(), size)
	if err != nil {
		t.Fatal(err)
	}
	return m
}

func web(t *testing.T, size, related int) *bff.WebBFF {
	t.Helper()
	w, err := bff.NewWebBFF(catalog(), size, related)
	if err != nil {
		t.Fatal(err)
	}
	return w
}

// jsonKeys returns the field names a client receives for v.
func jsonKeys(t *testing.T, v any) []string {
	t.Helper()
	data, _ := json.Marshal(v)
	var m map[string]any
	if err := json.Unmarshal(data, &m); err != nil {
		t.Fatal(err)
	}
	keys := []string{}
	for k := range m {
		keys = append(keys, k)
	}
	return keys
}

func TestMobileCardsHaveFourFieldsAndAThumbnail(t *testing.T) {
	page, err := mobile(t, 2).ProductList(1)
	if err != nil {
		t.Fatal(err)
	}
	if len(page.Items) != 2 || page.Items[0].ThumbnailURL != "https://img/p1.jpg?w=200" || page.NextPage == nil || *page.NextPage != 2 {
		t.Fatalf("got %+v", page)
	}
	if n := len(jsonKeys(t, page.Items[0])); n != 4 {
		t.Fatalf("card has %d fields", n)
	}
}

func TestMobileLastPageHasNoNextPage(t *testing.T) {
	page, _ := mobile(t, 2).ProductList(3)
	if len(page.Items) != 1 || page.NextPage != nil {
		t.Fatalf("got %+v", page)
	}
}

func TestMobileDetailHidesTheStockCount(t *testing.T) {
	d, err := mobile(t, 2).ProductDetail("p2")
	if err != nil {
		t.Fatal(err)
	}
	if d.InStock {
		t.Fatal("p2 has no stock")
	}
	for _, k := range jsonKeys(t, d) {
		if k == "stock" || k == "weight_grams" || k == "description" {
			t.Fatalf("mobile detail leaks %q", k)
		}
	}
}

func TestWebPageHasPageNumbersAndFullViews(t *testing.T) {
	page, err := web(t, 4, 3).ProductList(2)
	if err != nil {
		t.Fatal(err)
	}
	if page.Page != 2 || page.PageSize != 4 || page.TotalItems != 5 || page.TotalPages != 2 || len(page.Items) != 1 ||
		page.Items[0].Description != "Warm" || !page.Items[0].InStock {
		t.Fatalf("got %+v", page)
	}
}

func TestWebDetailIncludesRelatedItemsOfTheSameCategory(t *testing.T) {
	d, err := web(t, 4, 3).ProductDetail("p1")
	if err != nil {
		t.Fatal(err)
	}
	want := []bff.RelatedItem{{ID: "p2", Name: "Road Shoe", PriceCents: 7999}, {ID: "p4", Name: "Hiking Boot", PriceCents: 15000}}
	if !reflect.DeepEqual(d.Related, want) || d.Name != "Trail Shoe" {
		t.Fatalf("got %+v", d)
	}
	// The embedded view's fields appear at the top level of the JSON.
	data, _ := json.Marshal(d)
	if !strings.Contains(string(data), `"id":"p1"`) || !strings.Contains(string(data), `"related":[`) {
		t.Fatalf("json %s", data)
	}
}

func TestRelatedLimitIsRespected(t *testing.T) {
	d, _ := web(t, 4, 1).ProductDetail("p1")
	if len(d.Related) != 1 || d.Related[0].ID != "p2" {
		t.Fatalf("got %+v", d.Related)
	}
	d, _ = web(t, 4, 0).ProductDetail("p1")
	if d.Related == nil || len(d.Related) != 0 {
		t.Fatalf("want empty non-nil related, got %#v", d.Related)
	}
}

func TestPageBelowOneIsAnError(t *testing.T) {
	if _, err := mobile(t, 2).ProductList(0); !errors.Is(err, bff.ErrInvalidPage) {
		t.Errorf("mobile: %v", err)
	}
	if _, err := web(t, 4, 3).ProductList(-1); !errors.Is(err, bff.ErrInvalidPage) {
		t.Errorf("web: %v", err)
	}
}

func TestUnknownProductIsAnError(t *testing.T) {
	if _, err := mobile(t, 2).ProductDetail("nope"); !errors.Is(err, bff.ErrUnknownProduct) {
		t.Errorf("mobile: %v", err)
	}
	if _, err := web(t, 4, 3).ProductDetail("nope"); !errors.Is(err, bff.ErrUnknownProduct) {
		t.Errorf("web: %v", err)
	}
}

func TestInvalidConfigIsRejected(t *testing.T) {
	if _, err := bff.NewMobileBFF(catalog(), 0); !errors.Is(err, bff.ErrInvalidConfig) {
		t.Errorf("mobile: %v", err)
	}
	if _, err := bff.NewWebBFF(catalog(), 4, -1); !errors.Is(err, bff.ErrInvalidConfig) {
		t.Errorf("web: %v", err)
	}
}

// TestOneGeneralAPIFitsNeitherClient shows the trade-off the pattern solves:
// the raw catalog product carries fields the phone never shows (and internal
// ones such as stock and weight), while it lacks the related items the web
// page needs, which would cost the browser one more round trip.
func TestOneGeneralAPIFitsNeitherClient(t *testing.T) {
	general := jsonKeys(t, catalog().ListProducts(0, 1)[0])
	m, err := mobile(t, 2).ProductList(1)
	if err != nil {
		t.Fatal(err)
	}
	card := jsonKeys(t, m.Items[0])
	if len(general) != 8 || len(card) != 4 {
		t.Fatalf("general has %d fields, mobile card %d", len(general), len(card))
	}
	for _, k := range card {
		if k == "stock" || k == "weight_grams" || k == "description" {
			t.Errorf("mobile card leaks %q", k)
		}
	}
	for _, k := range general {
		if k == "related" {
			t.Fatal("general product has no related items")
		}
	}
	d, err := web(t, 4, 3).ProductDetail("p1")
	if err != nil {
		t.Fatal(err)
	}
	if len(d.Related) == 0 {
		t.Fatal("web detail should already include related items")
	}
}
