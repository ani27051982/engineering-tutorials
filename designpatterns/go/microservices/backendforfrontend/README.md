# Backend for Frontend (BFF) (Go)

Package `backendforfrontend` · tests: `backendforfrontend_test.go` (unit), `tests/integration/bff_discovery_composition_test.go`, `tests/regression/communication_test.go`.

## What it is
One backend **per kind of client**, usually owned by the team that builds that client. Each BFF calls the same general-purpose domain services and shapes the answer to what its screens need. Here one `Catalog` (the product domain service) sits behind a `MobileBFF` and a `WebBFF`.

### Why one general-purpose API fits neither client
- **Fields.** A shared API has to return the union of what every client needs. The phone then downloads the description, the category, the full-size image URL, and even internal fields such as `WeightGrams` and the exact `Stock` count, over a cellular link, to show four fields.
- **Page size.** One page size is too big for an infinite-scroll list on a phone and too small for a desktop grid with a numbered pager.
- **Round trips.** The website's product page also shows related items. With only the general API it makes one call for the product and more for related items (under-fetching), each a round trip from the browser.
- The usual "fix" is query flags for every client (`?fields=...&thumb=1&withRelated=1`), which turns the shared API into a pile of client-specific special cases that every team must coordinate on. A BFF moves that shaping next to the client that needs it.

## How it works
| Endpoint | Response |
|---|---|
| `MobileBFF.ProductList(page)` | cards of id, name, price in cents and `ThumbnailURL`; page size 2; `NextPage` is `page + 1` when more products follow, else `nil` |
| `MobileBFF.ProductDetail(id)` | id, name, price, `ThumbnailURL`, `InStock` |
| `WebBFF.ProductList(page)` | full product views (id, name, description, price, `ImageURL`, category, `InStock`), page size 4, plus `page`, `PageSize`, `TotalItems`, `TotalPages` |
| `WebBFF.ProductDetail(id)` | the full view plus `Related`: up to 3 related items (id, name, price) |

- Pages are 1-based. Page 0 fails with `ErrInvalidPage`; a page past the end is an empty page, not an error. A page size below 1 at construction fails with `ErrInvalidConfig`.
- `ThumbnailURL = ImageURL + "?w=200"`; `InStock = Stock > 0` (the stock count itself stays private); `TotalPages = ceil(TotalItems / PageSize)`.
- Related items: same category, catalog order, the product itself excluded, at most the related limit. The web BFF aggregates them server-side, so the browser makes one request.
- An unknown product id fails with `ErrUnknownProduct` in both BFFs.

## When to use it
- Clients differ a lot (phone, web, TV, partner API) in fields, page sizes and screens.
- Separate teams own the clients and should not have to negotiate every change to a shared API.
- Do not use it when there is only one client, or when the clients want the same thing: then it is just duplication.

## Trade-offs
| Pro | Con |
|---|---|
| Each client gets exactly the payload it needs, in one round trip | More deployables to build, run and monitor |
| Client teams change their BFF without breaking other clients | Shaping code is duplicated between BFFs |
| Internal fields stay hidden behind the BFF | Business rules tend to leak into BFFs; keep them in the domain service |

## API
| Member | Meaning |
|---|---|
| `Product{ID, Name, Description, PriceCents, ImageURL, Category, Stock, WeightGrams}` | domain model |
| `NewCatalog(products) *Catalog`: `Count`, `ListProducts(offset, limit)`, `GetProduct(id)`, `RelatedProducts(id, limit)` | the general-purpose domain service |
| `NewMobileBFF(catalog, pageSize) (*MobileBFF, error)`: `ProductList(page)`, `ProductDetail(id)` | `DefaultMobilePageSize = 2`; `NextPage` is a `*int` |
| `NewWebBFF(catalog, pageSize, relatedLimit) (*WebBFF, error)`: `ProductList(page)`, `ProductDetail(id)` | `DefaultWebPageSize = 4`, `DefaultWebRelatedLimit = 3` |
| `ThumbnailURL(imageURL)` | the mobile image rule |
| `ErrUnknownProduct`, `ErrInvalidPage`, `ErrInvalidConfig` | sentinels; response structs carry snake_case JSON tags |

## Usage
```go
catalog := backendforfrontend.NewCatalog([]backendforfrontend.Product{
	{ID: "p1", Name: "Trail Shoe", Description: "Light", PriceCents: 8999, ImageURL: "https://img.example/p1.jpg", Category: "shoes", Stock: 12, WeightGrams: 640},
	{ID: "p2", Name: "Road Shoe", Description: "Cushioned", PriceCents: 7999, ImageURL: "https://img.example/p2.jpg", Category: "shoes", Stock: 0, WeightGrams: 580},
})
mobile, _ := backendforfrontend.NewMobileBFF(catalog, backendforfrontend.DefaultMobilePageSize)
d, _ := mobile.ProductDetail("p2") // ThumbnailURL ".../p2.jpg?w=200", InStock false
web, _ := backendforfrontend.NewWebBFF(catalog, backendforfrontend.DefaultWebPageSize, backendforfrontend.DefaultWebRelatedLimit)
w, _ := web.ProductDetail("p1") // w.Related == []RelatedItem{{ID: "p2", ...}}
```

## Common mistakes
- Putting business rules (pricing, stock reservation) in a BFF; it should only call, aggregate and shape.
- Copying the domain object straight through, leaking internal fields such as stock counts or weights.
- Offering a next page when the last page is exactly full (the client then fetches an empty page).
- Treating a page past the end as an error; infinite scroll asks for it all the time.
- One BFF per screen instead of per client type.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/backendforfrontend/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
