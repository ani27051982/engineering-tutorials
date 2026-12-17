# Catalog (Angular 14)

**Concept.** Load data over HTTP, combine it with user input and other state,
and render one consistent view model.

## Files

| File | Role |
|---|---|
| `catalog.module.ts` | Lazy feature NgModule; **provides `CartStore`** in the lazy module's injector |
| `product.service.ts` | `ProductService.getProducts()`: `HttpClient.get('/api/products.json')` |
| `cart-store.service.ts` | `CartStore`: the cart in a `BehaviorSubject`, rules from `core/logic/cart.ts` |
| `catalog.component.ts` | Typed filter form + `combineLatest` + one `async` pipe |
| `../core/api.interceptor.ts` | Class `HttpInterceptor` that tags every `/api/` request |
| `../shared/load-state.ts` | `toLoadState()`: loading / error / data from one observable |

## The Angular 14 idiom

The filter form is **typed**, so the query handed to `filterProducts()` is
checked by the compiler (`sort` really is a `SortKey`):

```ts
readonly filters = new FormGroup({
  search: new FormControl(DEFAULT_QUERY.search, { nonNullable: true }),
  category: new FormControl(DEFAULT_QUERY.category, { nonNullable: true }),
  sort: new FormControl<SortKey>(DEFAULT_QUERY.sort, { nonNullable: true }),
});
const query$: Observable<CatalogQuery> = this.filters.valueChanges.pipe(
  startWith(null),
  map(() => this.filters.getRawValue()),
);
```

Services get `HttpClient` with `inject()`; the interceptor is still a class
registered with `HTTP_INTERCEPTORS`. The demo data lives in `public/api/`,
which `angular.json` copies to the site root.

## Common mistakes

- Feeding `filters.value` straight into a function that wants the full type:
  it is `Partial<…>`, because disabled controls are left out.
- `new FormControl('name')` for a union type: the type is inferred as
  `string`; write `new FormControl<SortKey>(...)`.
- Forgetting `startWith`: nothing renders until the user changes a filter.
- Providing `CartStore` in a component: the cart would reset on every visit.
