# Backend for Frontend (BFF) (Node.js)

Module `microservices/backendforfrontend/backend-for-frontend.js` · tests: `tests/unit/backendforfrontend.test.js`, `tests/integration/bff-discovery-composition.test.js`, `tests/regression/backendforfrontend.test.js`.

## What it is
One backend **per kind of client**, usually owned by the team that builds that client. Each BFF calls the same general-purpose domain services and shapes the answer to what its screens need. Here one `CatalogService` (the product domain service) sits behind a `MobileBff` and a `WebBff`.

### Why one general-purpose API fits neither client
- **Fields.** A shared API has to return the union of what every client needs. The phone then downloads the description, the category, the full-size image URL, and even internal fields such as `weightGrams` and the exact `stock` count, over a cellular link, to show four fields.
- **Page size.** One page size is too big for an infinite-scroll list on a phone and too small for a desktop grid with a numbered pager.
- **Round trips.** The website's product page also shows related items. With only the general API it makes one call for the product and more for related items (under-fetching), each a round trip from the browser.
- The usual "fix" is query flags for every client (`?fields=...&thumb=1&withRelated=1`), which turns the shared API into a pile of client-specific special cases that every team must coordinate on. A BFF moves that shaping next to the client that needs it.

## How it works
| Endpoint | Response |
|---|---|
| `MobileBff.productList(page)` | cards of id, name, price in cents and `thumbnailUrl`; page size 2; `nextPage` is `page + 1` when more products follow, else `null` |
| `MobileBff.productDetail(id)` | id, name, price, `thumbnailUrl`, `inStock` |
| `WebBff.productList(page)` | full product views (id, name, description, price, `imageUrl`, category, `inStock`), page size 4, plus `page`, `pageSize`, `totalItems`, `totalPages` |
| `WebBff.productDetail(id)` | the full view plus `related`: up to 3 related items (id, name, price) |

- Pages are 1-based. Page 0 fails with `InvalidPageError`; a page past the end is an empty page, not an error. A page size below 1 at construction fails with `RangeError`.
- `thumbnailUrl = imageUrl + "?w=200"`; `inStock = stock > 0` (the stock count itself stays private); `totalPages = ceil(totalItems / pageSize)`.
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
| product | `{id, name, description, priceCents, imageUrl, category, stock, weightGrams}` |
| `new CatalogService(products)`: `count()`, `listProducts(offset, limit)`, `getProduct(id)`, `relatedProducts(id, limit)` | the general-purpose domain service |
| `new MobileBff(catalog, { pageSize = 2 })`: `productList(page)`, `productDetail(id)` | `{items, nextPage}`, `{id, name, priceCents, thumbnailUrl, inStock}` |
| `new WebBff(catalog, { pageSize = 4, relatedLimit = 3 })`: `productList(page)`, `productDetail(id)` | `{items, page, pageSize, totalItems, totalPages}`, web view + `related` |
| `thumbnailUrl(imageUrl)` | the mobile image rule |
| `UnknownProductError`, `InvalidPageError` (a `RangeError`) | errors |

## Usage
```js
import { CatalogService, MobileBff, WebBff } from './backend-for-frontend.js';

const catalog = new CatalogService([
  { id: 'p1', name: 'Trail Shoe', description: 'Light', priceCents: 8999, imageUrl: 'https://img.example/p1.jpg', category: 'shoes', stock: 12, weightGrams: 640 },
  { id: 'p2', name: 'Road Shoe', description: 'Cushioned', priceCents: 7999, imageUrl: 'https://img.example/p2.jpg', category: 'shoes', stock: 0, weightGrams: 580 },
]);
new MobileBff(catalog).productDetail('p2'); // { ..., thumbnailUrl: '...p2.jpg?w=200', inStock: false }
new WebBff(catalog).productDetail('p1').related; // [{ id: 'p2', name: 'Road Shoe', priceCents: 7999 }]
```

## Common mistakes
- Putting business rules (pricing, stock reservation) in a BFF; it should only call, aggregate and shape.
- Copying the domain object straight through, leaking internal fields such as stock counts or weights.
- Offering a next page when the last page is exactly full (the client then fetches an empty page).
- Treating a page past the end as an error; infinite scroll asks for it all the time.
- One BFF per screen instead of per client type.

## How to run

`backend-for-frontend.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/backendforfrontend/backend-for-frontend.js
```
