# Catalog (Angular 18)

**Concept.** Server data plus local UI state: products come from
`GET /api/products.json`, three signals hold search, category and sort, and
`computed()` runs the shared `filterProducts()` whenever any of them changes.

## Files

| File | What it does |
|---|---|
| `product.service.ts` | `HttpClient.get` of the product list |
| `catalog.component.ts` | `toSignal()` over the request, `@let products = ...`, filter signals bound with `[(ngModel)]` |
| `cart-store.ts` | `CartStore`: the cart in a signal, rules from `core/logic/cart.ts` |
| `cart-summary.component.ts` | Count, total and Clear cart: `input.required()` and `output()` |

`app.routes.ts` also redirects the old-style URL `/shop/:category` to
`/catalog?category=...` with a redirect function.

## The Angular 18 idioms

```html
} @else {
  @let products = state().data ?? [];
  ...
  <button [disabled]="!cart.canAdd(products, p.id)" (click)="cart.add(products, p.id)">
```

`@let` (18.1, developer preview) replaces v17's nested
`@if (state().data; as products)`: it names a value for the rest of the block
and is re-evaluated on every render.

```ts
{
  path: 'shop/:category',
  redirectTo: ({ params }) => inject(Router).createUrlTree(['/catalog'], { queryParams: { category: params['category'] } }),
}
```

A redirect function (18.0) runs in an injection context and can return a
`UrlTree`, so it can move a path parameter into the query string.

## Common mistakes

- Expecting `@let` to be assignable: it is read-only; change the signal it reads.
- Using `@let` before its declaration in the template: it is only visible below it.
- Forgetting that an `HttpClient` request counts as a pending task: in a
  zoneless test `fixture.whenStable()` waits for a request the test has not
  flushed yet (see `settle()` in `tests/helpers.ts`).
- Keeping prices in floats. Everything is integer cents.
