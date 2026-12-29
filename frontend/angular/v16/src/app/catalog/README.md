# Catalog (Angular 16)

**Concept.** Server data plus local UI state: products come from
`GET /api/products.json`, the search/category/sort form filters them with the
shared `filterProducts()`, and a cart store tracks what was added.

## Files

| File | What it does |
|---|---|
| `product.service.ts` | `HttpClient.get` of the product list |
| `catalog.component.ts` | Typed reactive form, `toSignal()` for the request and the form, `computed()` for the visible list |
| `cart-store.ts` | `CartStore`: the cart in a signal, rules from `core/logic/cart.ts` |
| `cart-summary.component.ts` | Count, total and the Clear cart button (required inputs) |

## The Angular 16 idiom: RxJS interop and router input binding

```ts
readonly state = toSignal(toLoadState(inject(ProductService).getProducts()), {
  initialValue: loadingState<Product[]>(),
});
private readonly query = toSignal(this.filters.valueChanges.pipe(map(() => this.filters.getRawValue())), {
  initialValue: this.filters.getRawValue(),
});
readonly visible = computed(() => filterProducts(this.state().data ?? [], this.query()));
```

`toSignal()` subscribes once and unsubscribes when the component is destroyed.
With `provideRouter(routes, withComponentInputBinding())` the query string
`/catalog?category=toys&q=wood` arrives as the `category` and `q` inputs, no
`ActivatedRoute` needed.

## Common mistakes

- Trusting the declared type of a router input: `?q=a&q=b` arrives as an array,
  whatever `@Input() q: string` says, and `q.trim()` then breaks the page.
- Calling `toSignal()` outside an injection context (in `ngOnInit`): it needs
  a field initializer, the constructor, or an explicit `injector`.
- Forgetting `initialValue`: the signal is `undefined` until the first emission.
- Expecting `valueChanges` to emit the starting value; it only emits changes.
- Keeping prices in floats. Everything is integer cents, formatted by the
  `money` pipe.
