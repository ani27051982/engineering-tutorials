# Catalog (Angular 13)

**Concept.** Load data over HTTP, combine it with user input and other state,
and render one consistent view model.

## Files

| File | Role |
|---|---|
| `catalog.module.ts` | Lazy feature NgModule; **provides `CartStore`** in the lazy module's injector |
| `product.service.ts` | `ProductService.getProducts()`: `HttpClient.get('/api/products.json')` |
| `cart-store.service.ts` | `CartStore`: the cart in a `BehaviorSubject`, rules from `core/logic/cart.ts` |
| `catalog.component.ts` | Filters form + `combineLatest` + one `async` pipe |
| `../core/api.interceptor.ts` | Class `HttpInterceptor` that tags every `/api/` request |
| `../shared/load-state.ts` | `toLoadState()`: loading / error / data from one observable |

## The Angular 13 idiom

- `HttpClientModule` imported once in `AppModule`; an `HttpInterceptor`
  **class** registered with the `HTTP_INTERCEPTORS` multi-provider.
- The demo data lives in `public/api/` and `angular.json` copies it to the site
  root (`{"glob": "**/*", "input": "public", "output": "/"}`), so the same URL
  works in `ng serve` and in the production build.
- Untyped filter form: `filters.valueChanges` is `Observable<any>`.

```ts
const products$ = toLoadState(products.getProducts());
const query$ = this.filters.valueChanges.pipe(startWith(this.filters.value));
this.view$ = combineLatest([products$, query$, cart.cart$]).pipe(map(([load, query, cart]) => /* … */));
```

## Common mistakes

- Subscribing in the component and copying into fields: you then own the
  unsubscription and must call `markForCheck()` under `OnPush`. The `async`
  pipe does both.
- Forgetting `startWith`: `valueChanges` only fires on change, so nothing
  renders until the user types.
- No `catchError` on the request: a failure ends the whole `combineLatest`
  stream, and the page stays on "Loading…". A `catchError` after
  `combineLatest` shows the error, but then the stream is over too, and the
  filters and the cart no longer do anything.
- Providing `CartStore` in a component: the cart would reset every time you
  leave the page.
