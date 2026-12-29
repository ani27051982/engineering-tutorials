# Catalog (Angular 19)

**Concept.** Server data plus local UI state: products come from
`GET /api/products.json`, signals hold search, category and sort, and
`computed()` runs the shared `filterProducts()` whenever any of them changes.

## Files

| File | What it does |
|---|---|
| `product.service.ts` | `HttpClient.get` of the product list |
| `catalog.component.ts` | `rxResource()` for the request, `linkedSignal()` for the category, `@let list` |
| `cart-store.ts` | `CartStore`: the cart in a signal, rules from `core/logic/cart.ts` |
| `cart-summary.component.ts` | Count, total and Clear cart |

## The Angular 19 idioms

```ts
readonly category = input(undefined, { transform: singleValue }); // ?category=toys; an array (given twice) is ignored
readonly products = rxResource({ loader: () => this.productService.getProducts() });
readonly selectedCategory = linkedSignal(() => this.category() || 'all');
```

```html
@if (products.error()) {
  <p role="alert">Could not load products</p>
} @else if (products.hasValue()) {
  @let list = products.value();
  ...
} @else {
  <p>Loading products…</p>
}
```

- `rxResource()` (experimental) replaces `toSignal(toLoadState(request$))`:
  the loading, error and value states are signals on the resource itself.
- `linkedSignal()` replaces v17/v18's `signal()` + `effect()` pair: it is
  reset from the URL input whenever that changes, and the select can still
  write to it with `[(ngModel)]`.

## Common mistakes

- Testing `isLoading()` first: a resource can also be idle, neither loading nor
  loaded. In 19.2 that is when `request` returns `undefined`; up to 19.1 every
  resource was idle until its loader started. Check `error()` and `hasValue()`
  and treat the rest as loading.
- Writing a `linkedSignal` from an `effect()` "to keep it in sync": that is
  exactly what its computation already does.
- Expecting `resource()`'s loader to re-run when a signal it reads changes:
  only the `request` function is tracked (19.x).
