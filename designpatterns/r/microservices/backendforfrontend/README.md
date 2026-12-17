# Backend for Frontend (BFF) (R)

File `microservices/backendforfrontend/backendforfrontend.R` · tests: `tests/unit/test-backendforfrontend.R`, `tests/integration/test-bff-discovery-composition.R`, `tests/regression/test-fixture-backendforfrontend.R`.

## What it is
One backend **per kind of client**, usually owned by the team that builds that client. Each BFF calls the same general-purpose domain services and shapes the answer to what its screens need. Here one `CatalogService` (the product domain service) sits behind a `MobileBff` and a `WebBff`.

### Why one general-purpose API fits neither client
- **Fields.** A shared API has to return the union of what every client needs. The phone then downloads the description, the category, the full-size image URL, and even internal fields such as `weight_grams` and the exact `stock` count, over a cellular link, to show four fields.
- **Page size.** One page size is too big for an infinite-scroll list on a phone and too small for a desktop grid with a numbered pager.
- **Round trips.** The website's product page also shows related items. With only the general API it makes one call for the product and more for related items (under-fetching), each a round trip from the browser.
- The usual "fix" is query flags for every client (`?fields=...&thumb=1&withRelated=1`), which turns the shared API into a pile of client-specific special cases that every team must coordinate on. A BFF moves that shaping next to the client that needs it.

## How it works
| Endpoint | Response |
|---|---|
| `MobileBff.product_list(page)` | cards of id, name, price in cents and `thumbnail_url`; page size 2; `next_page` is `page + 1` when more products follow, else `NULL` |
| `MobileBff.product_detail(id)` | id, name, price, `thumbnail_url`, `in_stock` |
| `WebBff.product_list(page)` | full product views (id, name, description, price, `image_url`, category, `in_stock`), page size 4, plus `page`, `page_size`, `total_items`, `total_pages` |
| `WebBff.product_detail(id)` | the full view plus `related`: up to 3 related items (id, name, price) |

- Pages are 1-based. Page 0 fails with `invalid_page_error`; a page past the end is an empty page, not an error. A page size below 1 at construction fails with `invalid_argument_error`.
- `thumbnail_url = image_url + "?w=200"`; `in_stock = stock > 0` (the stock count itself stays private); `total_pages = ceil(total_items / page_size)`.
- Related items: same category, catalog order, the product itself excluded, at most the related limit. The web BFF aggregates them server-side, so the browser makes one request.
- An unknown product id fails with `unknown_product_error` in both BFFs.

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
| product | `list(id, name, description, price_cents, image_url, category, stock, weight_grams)` |
| `CatalogService$new(products)`: `$count()`, `$list_products(offset, limit)`, `$get_product(id)`, `$related_products(id, limit)` | the general-purpose domain service |
| `MobileBff$new(catalog, page_size = 2L)`: `$product_list(page)`, `$product_detail(id)` | `list(items, next_page)`; `next_page` is `NULL` at the end |
| `WebBff$new(catalog, page_size = 4L, related_limit = 3L)`: `$product_list(page)`, `$product_detail(id)` | `list(items, page, page_size, total_items, total_pages)`; detail adds `related` |
| `thumbnail_url(image_url)`, `web_product_view(product)` | the shaping helpers |
| conditions `unknown_product_error`, `invalid_page_error`, `invalid_argument_error` | errors |

## Usage
```r
shoe <- function(id, stock) list(id = id, name = paste("Shoe", id), description = "Light",
  price_cents = 8999L, image_url = sprintf("https://img.example/%s.jpg", id), category = "shoes",
  stock = stock, weight_grams = 640L)
catalog <- CatalogService$new(list(shoe("p1", 12L), shoe("p2", 0L)))
MobileBff$new(catalog)$product_detail("p2")$in_stock # FALSE
WebBff$new(catalog)$product_detail("p1")$related[[1]]$id # "p2"
```

## Common mistakes
- Putting business rules (pricing, stock reservation) in a BFF; it should only call, aggregate and shape.
- Copying the domain object straight through, leaking internal fields such as stock counts or weights.
- Offering a next page when the last page is exactly full (the client then fetches an empty page).
- Treating a page past the end as an error; infinite scroll asks for it all the time.
- One BFF per screen instead of per client type.

## How to run

`backendforfrontend.R` ends with a demo that exercises this lesson and prints each step;
it sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed
as a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/backendforfrontend/backendforfrontend.R
```
