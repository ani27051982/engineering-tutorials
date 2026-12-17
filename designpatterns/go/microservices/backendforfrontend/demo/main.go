// Command demo runs the Backend for Frontend lesson and prints each step.
//
// One product catalog, two backends shaped for two clients: the mobile BFF
// sends small cards with thumbnails and a "next page" cursor; the web BFF
// sends full views with page totals and related products. The demo prints
// both shapes as JSON (what each client would receive) and the invalid-page,
// unknown-product and invalid-config errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/backendforfrontend/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"

	bff "tutorials/designpatterns/microservices/backendforfrontend"
)

func asJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

func main() {
	fmt.Println("== Backend for frontend ==")
	catalog := bff.NewCatalog([]bff.Product{
		{ID: "p1", Name: "Pen", Description: "Blue gel pen", PriceCents: 150, ImageURL: "https://img/p1.png", Category: "stationery", Stock: 40, WeightGrams: 10},
		{ID: "p2", Name: "Notebook", Description: "A5, ruled", PriceCents: 320, ImageURL: "https://img/p2.png", Category: "stationery", Stock: 0, WeightGrams: 200},
		{ID: "p3", Name: "Mug", Description: "350 ml", PriceCents: 900, ImageURL: "https://img/p3.png", Category: "kitchen", Stock: 5, WeightGrams: 300},
	})
	mobile, _ := bff.NewMobileBFF(catalog, bff.DefaultMobilePageSize)
	web, _ := bff.NewWebBFF(catalog, bff.DefaultWebPageSize, bff.DefaultWebRelatedLimit)

	// Same data, two payloads: mobile wants fewer bytes, web wants everything.
	m1, _ := mobile.ProductList(1)
	fmt.Printf("mobile ProductList(1) -> %s\n", asJSON(m1))
	m2, _ := mobile.ProductList(2)
	fmt.Printf("mobile ProductList(2) -> %s (last page: next_page is null)\n", asJSON(m2))
	md, _ := mobile.ProductDetail("p2")
	fmt.Printf("mobile ProductDetail(p2) -> %s\n", asJSON(md))

	w1, _ := web.ProductList(1)
	fmt.Printf("web ProductList(1) -> %d items, page %d of %d, first %s\n", len(w1.Items), w1.Page, w1.TotalPages, asJSON(w1.Items[0]))
	wd, _ := web.ProductDetail("p1")
	fmt.Printf("web ProductDetail(p1) related -> %s\n", asJSON(wd.Related))

	// Edge case: a page past the end is an empty list, not an error.
	m9, _ := mobile.ProductList(9)
	fmt.Printf("mobile ProductList(9) -> %s\n", asJSON(m9))

	if _, err := mobile.ProductList(0); err != nil {
		fmt.Printf("mobile ProductList(0) -> error: %v\n", err)
	}
	if _, err := web.ProductDetail("p404"); err != nil {
		fmt.Printf("web ProductDetail(p404) -> error: %v\n", err)
	}
	if _, err := bff.NewWebBFF(catalog, 0, 1); err != nil {
		fmt.Printf("NewWebBFF(page size 0) -> error: %v\n", err)
	}
}
