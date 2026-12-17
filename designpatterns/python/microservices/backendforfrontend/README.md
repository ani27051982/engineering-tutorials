# Backend for Frontend (BFF)

Package `microservices.backendforfrontend` (`bff.py`) · tests: `tests/unit/test_backendforfrontend.py`, `tests/integration/test_bff_discovery_composition.py`, `tests/regression/test_fixture_backendforfrontend.py`.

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
| `MobileBff.product_list(page)` | cards of id, name, price in cents and `thumbnail_url`; page size 2; `next_page` is `page + 1` when more products follow, else `None` |
| `MobileBff.product_detail(id)` | id, name, price, `thumbnail_url`, `in_stock` |
| `WebBff.product_list(page)` | full product views (id, name, description, price, `image_url`, category, `in_stock`), page size 4, plus `page`, `page_size`, `total_items`, `total_pages` |
| `WebBff.product_detail(id)` | the full view plus `related`: up to 3 related items (id, name, price) |

- Pages are 1-based. Page 0 fails with `InvalidPageError`; a page past the end is an empty page, not an error. A page size below 1 at construction fails with `ValueError`.
- `thumbnail_url = image_url + "?w=200"`; `in_stock = stock > 0` (the stock count itself stays private); `total_pages = ceil(total_items / page_size)`.
- Related items: same category, catalog order, the product itself excluded, at most the related limit. The web BFF aggregates them server-side, so the browser makes one request.
- An unknown product id fails with `UnknownProductError` in both BFFs.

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
| `Product(id, name, description, price_cents, image_url, category, stock, weight_grams)` | domain dataclass |
| `CatalogService(products)`: `count()`, `list_products(offset, limit)`, `get_product(id)`, `related_products(id, limit)` | the general-purpose domain service |
| `MobileBff(catalog, page_size=2)`: `product_list(page)`, `product_detail(product_id)` | returns `MobileProductPage` / `MobileProductDetail` |
| `WebBff(catalog, page_size=4, related_limit=3)`: `product_list(page)`, `product_detail(product_id)` | returns `WebProductPage` / `WebProductDetail` |
| `thumbnail_url(image_url)` | the mobile image rule |
| `UnknownProductError` (`LookupError`), `InvalidPageError` (`ValueError`) | errors |

## Usage
```python
from microservices.backendforfrontend import CatalogService, MobileBff, Product, WebBff

catalog = CatalogService([
    Product("p1", "Trail Shoe", "Light trail shoe", 8999, "https://img.example/p1.jpg", "shoes", 12, 640),
    Product("p2", "Road Shoe", "Cushioned", 7999, "https://img.example/p2.jpg", "shoes", 0, 580),
])
detail = MobileBff(catalog).product_detail("p2")
assert detail.thumbnail_url.endswith("p2.jpg?w=200") and detail.in_stock is False
assert [r.id for r in WebBff(catalog).product_detail("p1").related] == ["p2"]
```

## Common mistakes
- Putting business rules (pricing, stock reservation) in a BFF; it should only call, aggregate and shape.
- Copying the domain object straight through, leaking internal fields such as stock counts or weights.
- Offering a next page when the last page is exactly full (the client then fetches an empty page).
- Treating a page past the end as an error; infinite scroll asks for it all the time.
- One BFF per screen instead of per client type.

## How to run

The `main()` at the end of [bff.py](bff.py) is a runnable demo (one catalog
served by two BFFs, each shaping the data for its own client); run it from the
language folder:

```bash
cd designpatterns/python
python3 -m microservices.backendforfrontend.bff
```
