# What's new in Angular 18

Angular 18 shipped in May 2024 and 18.1 in July 2024. Each demo lives on
`/whats-new` inside `data-testid="whatsnew-demo"` and is unit-tested in
`tests/unit/whats-new.spec.ts`.

| Feature | Status | Demo |
|---|---|---|
| Zoneless change detection, `provideExperimentalZonelessChangeDetection()` | experimental | `zoneless-demo.component.ts`: one timer updates a signal (shown), another a plain field (not shown until the next render, whatever causes it) |
| `@let` template variables (18.1) | developer preview | `let-demo.component.ts`: a price calculation built from `@let` lines |
| `redirectTo` as a function | stable | links to `/shop/toys` and `/shop/kitchen` (see `app.routes.ts`) |
| Default content in `<ng-content>` | stable | `../shared/notice.component.ts`, toggled between default and projected text |
| Unified form events, `control.events` | stable | `form-events-demo.component.ts`: a log of value, status, pristine and touched events |

Mentioned, not demoed: control flow and `@defer` became stable; new
projects get `provideZoneChangeDetection({ eventCoalescing: true })` and a
`public/` folder; event replay for SSR (developer preview); `input()`,
`model()`, `output()` and signal queries stay in developer preview.

## Common mistakes

- Turning on zoneless in an app that still updates plain fields from
  timers, promises or third-party callbacks: those views stop updating.
- Leaving zone.js in `polyfills` after switching to zoneless: it still loads
  (and costs bytes) even though Angular ignores it.
- Treating `@let` like a variable you can reassign.
