# What's new in Angular 19

Angular 19 shipped in November 2024; 19.1 (January 2025) and 19.2
(February 2025) followed. Each demo lives on `/whats-new` inside
`data-testid="whatsnew-demo"` and is unit-tested in
`tests/unit/whats-new.spec.ts`.

| Feature | Status | Demo file |
|---|---|---|
| `linkedSignal()` | experimental in 19.0, developer preview in later 19.x | `linked-signal-demo.component.ts`: a delivery option that survives or resets when the country changes |
| `resource()` / `rxResource()` | experimental | `resource-demo.component.ts`: a Promise loader with abort, status and reload |
| `afterRenderEffect()` | experimental | `after-render-effect-demo.component.ts`: focus an input after it is rendered (with `viewChild()`) |
| Standalone by default | stable | `standalone-demo.component.ts`: `isStandalone()` on classes without the flag |
| Incremental hydration | developer preview | explained only: this app has no SSR |

Also: `@let`, `input()`, `model()`, `output()` and signal queries are
stable; `effect()` (still developer preview) runs at a new time and no
longer needs `allowSignalWrites`; `httpResource()` arrived in 19.2
(experimental); zoneless stays experimental and this app keeps using it.

```ts
readonly choice = linkedSignal<string[], string>({
  source: this.options,
  computation: (options, previous) => (previous && options.includes(previous.value) ? previous.value : options[0]),
});
```

## Common mistakes

- Using `effect()` for DOM work that needs the rendered element; use
  `afterRenderEffect()` (or `afterNextRender()` for a one-off).
- Printing `resource.status()` directly: in 19 it is a numeric enum
  (`ResourceStatus[status]` gives the name).
- Writing `@defer (hydrate on ...)` in an app without SSR and incremental
  hydration enabled: there is nothing to hydrate.
