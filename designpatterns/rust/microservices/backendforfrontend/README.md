# Backend for Frontend (BFF) (Rust)

Module `microservices::backendforfrontend` · tests: inline `#[cfg(test)]`, `tests/integration/bff_discovery_composition.rs`, `tests/regression/communication_fixtures.rs` and `communication_bugs.rs`.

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

- Pages are 1-based. Page 0 fails with `BffError::InvalidPage`; a page past the end is an empty page, not an error. A page size below 1 at construction fails with `BffError::InvalidConfig`.
- `thumbnail_url = image_url + "?w=200"`; `in_stock = stock > 0` (the stock count itself stays private); `total_pages = ceil(total_items / page_size)`.
- Related items: same category, catalog order, the product itself excluded, at most the related limit. The web BFF aggregates them server-side, so the browser makes one request.
- An unknown product id fails with `BffError::UnknownProduct` in both BFFs.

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
| `Product { id, name, description, price_cents, image_url, category, stock, weight_grams }` | domain model |
| `CatalogService::new(products)`: `count`, `list_products(offset, limit) -> &[Product]`, `get_product(id)`, `related_products(id, limit)` | the general-purpose domain service |
| `MobileBff::new(Rc<CatalogService>, page_size)`: `product_list(page)`, `product_detail(id)` | `MobileBff::DEFAULT_PAGE_SIZE = 2`; `next_page: Option<usize>` |
| `WebBff::new(Rc<CatalogService>, page_size, related_limit)`: `product_list(page)`, `product_detail(id)` | `DEFAULT_PAGE_SIZE = 4`, `DEFAULT_RELATED_LIMIT = 3`; `WebProductDetail { product, related }` |
| `thumbnail_url(image_url)` | the mobile image rule |
| `BffError::{UnknownProduct, InvalidPage, InvalidConfig}` | errors |

## Usage
```rust
use std::rc::Rc;
use designpatterns::microservices::backendforfrontend::*;

let shoe = |id: &str, stock| Product { id: id.into(), name: format!("Shoe {id}"), description: "Light".into(),
    price_cents: 8999, image_url: format!("https://img.example/{id}.jpg"), category: "shoes".into(),
    stock, weight_grams: 640 };
let catalog = Rc::new(CatalogService::new(vec![shoe("p1", 12), shoe("p2", 0)]));
let mobile = MobileBff::new(Rc::clone(&catalog), MobileBff::DEFAULT_PAGE_SIZE).unwrap();
assert!(!mobile.product_detail("p2").unwrap().in_stock);
let web = WebBff::new(catalog, WebBff::DEFAULT_PAGE_SIZE, WebBff::DEFAULT_RELATED_LIMIT).unwrap();
assert_eq!(web.product_detail("p1").unwrap().related[0].id, "p2");
```

## Common mistakes
- Putting business rules (pricing, stock reservation) in a BFF; it should only call, aggregate and shape.
- Copying the domain object straight through, leaking internal fields such as stock counts or weights.
- Offering a next page when the last page is exactly full (the client then fetches an empty page).
- Treating a page past the end as an error; infinite scroll asks for it all the time.
- One BFF per screen instead of per client type.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_backendforfrontend
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
