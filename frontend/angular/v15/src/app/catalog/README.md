# Catalog (Angular 15)

**Concept.** Load data over HTTP, combine it with user input and other state,
and render one consistent view model.

## Files

| File | Role |
|---|---|
| `catalog.routes.ts` | `CATALOG_ROUTES`, lazy-loaded with `loadChildren`; **`providers: [CartStore]` on the route** |
| `catalog.component.ts` | Standalone page: typed filter form + `combineLatest` + one `async` pipe |
| `product.service.ts` | `ProductService.getProducts()`: `HttpClient.get('/api/products.json')` |
| `cart-store.service.ts` | `CartStore`: the cart in a `BehaviorSubject`, rules from `core/logic/cart.ts` |
| `../core/http/api.interceptor.ts` | **Functional interceptor** that tags every `/api/` request |
| `../shared/load-state.ts` | `toLoadState()`: loading / error / data from one observable |

## The Angular 15 idiom

```ts
// main.ts: no HttpClientModule, no HTTP_INTERCEPTORS
provideHttpClient(withInterceptors([apiInterceptor]));

// core/http/api.interceptor.ts: a plain function
export const apiInterceptor: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith('/api/')) return next(req);
  return next(req.clone({ setHeaders: { [TUTORIAL_HEADER]: 'angular-v15' } }));
};

// catalog.routes.ts: route-level providers replace the feature module's
export const CATALOG_ROUTES: Routes = [{ path: '', title: 'Catalog', component: CatalogComponent, providers: [CartStore] }];
```

The demo data lives in `public/api/`, which `angular.json` copies to the
site root, so `/api/products.json` works in `ng serve` and in the build.

## Common mistakes

- Mixing `HttpClientModule` and `provideHttpClient()`: pick one; class
  interceptors only run with `withInterceptorsFromDi()`.
- Calling `inject()` inside the observable returned by `next(req)`: only the
  interceptor function body is an injection context.
- Feeding `filters.value` (a `Partial<…>`) where a full query is needed; use `getRawValue()`.
- Providing `CartStore` on the component: the cart would reset on every visit.
