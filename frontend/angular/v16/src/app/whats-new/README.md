# What's new in Angular 16

Angular 16 shipped in May 2023. Each feature below has a live demo on
`/whats-new` inside `data-testid="whatsnew-demo"`, and a unit test in
`tests/unit/whats-new.spec.ts`.

| Feature | Status in 16 | Demo file |
|---|---|---|
| `signal()`, `computed()`, `effect()` | developer preview | `signals-demo.component.ts` |
| `toSignal()`, `toObservable()` (`@angular/core/rxjs-interop`) | developer preview | `interop-demo.component.ts` |
| Required inputs (16.0), input `transform` with `booleanAttribute` (16.1) | stable | `inputs-demo.component.ts` |
| `DestroyRef`, `takeUntilDestroyed()` | `DestroyRef` stable, `takeUntilDestroyed` developer preview | `destroy-ref-demo.component.ts` |
| Router input binding (`withComponentInputBinding()`) | stable | links in `whats-new.component.ts`, used by the catalogue |

Mentioned, not demoed: the esbuild-based `browser-esbuild` builder (developer
preview; `npm run build:esbuild`), non-destructive hydration for SSR
(developer preview), `ng new --standalone`, experimental Jest support in the
CLI, and self-closing tags (added in 15.1).

```ts
readonly count = signal(0);
readonly doubled = computed(() => this.count() * 2);
constructor() {
  effect(() => console.log('count is', this.count()));
}
```

## Common mistakes

- Using `effect()` to keep one signal in sync with another; that is
  `computed()`. Effects are for side effects, which is why writing a signal
  inside one needs `allowSignalWrites: true` in 16.
- Forgetting that `toObservable()` emits asynchronously (it is built on an
  effect), so tests need change detection to see its values.
- Setting `required: true` and also giving the input a default value; the
  default is never used.
