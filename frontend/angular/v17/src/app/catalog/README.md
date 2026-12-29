# Catalog (Angular 17)

**Concept.** Server data plus local UI state: products come from
`GET /api/products.json`, three signals hold search, category and sort, and
`computed()` runs the shared `filterProducts()` whenever any of them changes.

## Files

| File | What it does |
|---|---|
| `product.service.ts` | `HttpClient.get` of the product list |
| `catalog.component.ts` | `toSignal()` over the request, filter signals bound with `[(ngModel)]`, `input()` for `?category=` |
| `cart-store.ts` | `CartStore`: the cart in a signal, rules from `core/logic/cart.ts` |
| `cart-summary.component.ts` | Count, total and Clear cart: `input.required()` and `output()` |

## The Angular 17 idioms

```html
<input data-testid="search" type="search" [(ngModel)]="search" />
@for (p of visible(); track p.id) { ... } @empty {
  <li data-testid="no-products">No products match</li>
}
```

```ts
readonly category = input(undefined, { transform: singleValue }); // ?category=toys; an array (given twice) is ignored
readonly selectedCategory = signal('all');
constructor() {
  effect(() => { const c = this.category(); if (c) this.selectedCategory.set(c); }, { allowSignalWrites: true });
}
```

The URL value and the user's choice are two sources for one signal; in 17 an
effect copies one into the other. (Angular 19's `linkedSignal()` replaces
this effect.)

## Common mistakes

- `@else if (x; as y)`: in 17 the `as` alias only works on a plain `@if`, so
  nest an `@if` inside `@else` (or use `@let` from 18.1).
- Forgetting that `ngModel` on a `<select>` compares strings; option values
  are strings unless you use `[ngValue]`.
- Calling `toSignal()` outside an injection context, or without `initialValue`.
- Keeping prices in floats. Everything is integer cents, formatted by the
  `money` pipe.
