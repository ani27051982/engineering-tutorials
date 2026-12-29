# What's new in Angular 17

Angular 17 shipped in November 2023; 17.1 (January 2024), 17.2 (February)
and 17.3 (March) added signal-based component APIs. Each demo lives on
`/whats-new` inside `data-testid="whatsnew-demo"` and is unit-tested in
`tests/unit/whats-new.spec.ts`.

| Feature | Status | Demo file |
|---|---|---|
| Built-in control flow: `@if`, `@for` (with `track`, `@empty`, `$index`, `$last`), `@switch` | developer preview in 17.0, stable in 18 | `control-flow-demo.component.ts` |
| Deferrable views: `@defer` with `@placeholder`, `@loading`, `@error`, `on interaction` | developer preview in 17.0, stable in 18 | `defer-demo.component.ts`, `prime-table.component.ts` |
| `input()` (17.1), `model()` (17.2), `output()` (17.3), two-way binding to signals (17.2) | developer preview | `signal-inputs-demo.component.ts` |

Mentioned, not demoed: the esbuild/Vite **application builder** as the
default (this project uses it), `signal()`/`computed()` becoming stable
(`effect()` stays developer preview), `withViewTransitions()`,
`afterRender()`/`afterNextRender()`, stable SSR hydration, standalone-by-default
`ng new`, and angular.dev.

```html
@defer (on interaction) {
  <app-prime-table [count]="12" />
} @placeholder {
  <button type="button">Load the prime table</button>
}
```

## Common mistakes

- `@for` without `track`: it is required (use a stable id, not `$index`, when
  items move or disappear).
- Literal `@`, `{` or `}` in template text: escape them as `&#64;`, `&#123;`, `&#125;`.
- Expecting `@defer` to lazy-load a component that is also imported and used
  elsewhere eagerly.
- Declaring the deferred component in the same file as the `@defer` block: there
  is no `import` to turn into a dynamic one, so it stays in the parent's chunk
  and nothing complains. Look for its name under "Lazy chunk files" in the
  build output (`prime-table-component` here).
