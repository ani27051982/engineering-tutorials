# Backend for Frontend (BFF)

Package `microservices.backendforfrontend` · tests: `tests/unit/microservices/backendforfrontend/`, plus the integration and regression suites (`backendforfrontend.json`).

## How to run

`MobileBff.java` has a `main` that runs this lesson on a small example and prints one line per step: one general catalog service, two BFFs that shape it for their client. The mobile BFF returns small pages of slim cards with thumbnails and a `nextPage` cursor; the web BFF returns bigger pages with totals and full details plus related products. An invalid page and an unknown product are rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.backendforfrontend.MobileBff
# or without make:
mvn -q compile && java -cp target/classes microservices.backendforfrontend.MobileBff
```

## What it is
One backend **per kind of client**, usually owned by the team that builds that client. Each BFF calls the same general-purpose domain services and shapes the answer to what its screens need. Here one `CatalogService` (the product domain service) sits behind a `MobileBff` and a `WebBff`.

### Why one general-purpose API fits neither client
- **Fields.** A shared API has to return the union of what every client needs. The phone then downloads `description`, `category`, the full-size image URL, and even internal fields such as `weightGrams` and the exact `stock` count, over a cellular link, to show four fields.
- **Page size.** One page size is too big for an infinite-scroll list on a phone and too small for a desktop grid with a numbered pager.
- **Round trips.** The website's product page also shows related items. With only the general API it makes one call for the product and more for related items (under-fetching), each a round trip from the browser.
- The usual "fix" is query flags for every client (`?fields=...&thumb=1&withRelated=1`), which turns the shared API into a pile of client-specific special cases that every team must coordinate on. A BFF moves that shaping next to the client that needs it.

## How it works
| Endpoint | Response |
|---|---|
| `MobileBff.productList(page)` | `MobileProductPage(items, nextPage)`: `MobileProductCard(id, name, priceCents, thumbnailUrl)`, page size 2, `nextPage` is `page + 1` when more products follow, else `null` |
| `MobileBff.productDetail(id)` | `MobileProductDetail(id, name, priceCents, thumbnailUrl, inStock)` |
| `WebBff.productList(page)` | `WebProductPage(items, page, pageSize, totalItems, totalPages)`: `WebProductView(id, name, description, priceCents, imageUrl, category, inStock)`, page size 4 |
| `WebBff.productDetail(id)` | `WebProductDetail` (the `WebProductView` fields plus `related`, up to 3 `RelatedItem(id, name, priceCents)`) |

- Pages are 1-based. `page < 1` throws `InvalidPageException`; a page past the end is an empty page, not an error. `pageSize < 1` at construction throws.
- `thumbnailUrl = imageUrl + "?w=200"`; `inStock = stock > 0` (the stock count itself stays private); `totalPages = ceil(totalItems / pageSize)`.
- Related items: same category, catalog order, the product itself excluded, at most `relatedLimit`. The web BFF aggregates them server-side, so the browser makes one request.
- An unknown product id throws `UnknownProductException` in both BFFs.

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
| `Product(id, name, description, priceCents, imageUrl, category, stock, weightGrams)` | domain record |
| `CatalogService(products)`: `count()`, `listProducts(offset, limit)`, `getProduct(id)`, `relatedProducts(id, limit)` | the general-purpose domain service |
| `MobileBff(catalog[, pageSize])`, `productList(page)`, `productDetail(id)`, `static thumbnailUrl(imageUrl)` | default page size 2 |
| `WebBff(catalog[, pageSize, relatedLimit])`, `productList(page)`, `productDetail(id)` | defaults 4 and 3 |

## Usage
```java
CatalogService catalog = new CatalogService(List.of(
        new Product("p1", "Trail Shoe", "Light trail shoe", 8999, "https://img.example/p1.jpg", "shoes", 12, 640),
        new Product("p2", "Road Shoe", "Cushioned", 7999, "https://img.example/p2.jpg", "shoes", 0, 580)));
new MobileBff(catalog).productDetail("p2");        // thumbnail ...p2.jpg?w=200, inStock=false
new WebBff(catalog).productDetail("p1").related(); // [RelatedItem[id=p2, ...]]
```

## Common mistakes
- Putting business rules (pricing, stock reservation) in a BFF; it should only call, aggregate and shape.
- Copying the domain object straight through, leaking internal fields such as stock counts or weights.
- Returning `nextPage` when the last page is exactly full (the client then fetches an empty page).
- Treating a page past the end as an error; infinite scroll asks for it all the time.
- One BFF per screen instead of per client type.
