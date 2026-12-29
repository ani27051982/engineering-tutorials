# What's new in Angular 15

Angular 15.0 was released on 16 November 2022. This lesson is a standalone
component, loaded through its **default export** (`loadComponent: () =>
import('./whats-new/whats-new.component')`, unwrapped by the router since 15).
Each demo sits inside `data-testid="whatsnew-demo"`.

| Demo | File | Feature |
|---|---|---|
| Directive composition API | `demos/host-directives-demo.component.ts` | `hostDirectives` composes `ToggleDirective` onto a component, renaming its input and output |
| `NgOptimizedImage` (stable) | `demos/optimized-image-demo.component.ts` | `ngSrc` + required size, lazy by default, `priority` → eager + `fetchpriority="high"` (local asset) |
| Functional guards and interceptors | `demos/functional-apis-demo.component.ts` | Runs the real `authGuard` with `EnvironmentInjector.runInContext()` and lists what `apiInterceptor` tagged |

```ts
@Component({
  selector: 'app-favorite-button',
  standalone: true,
  hostDirectives: [{ directive: ToggleDirective, inputs: ['on: favorite'], outputs: ['toggled: favoriteChange'] }],
  template: `{{ toggle.on ? '★ Saved' : '☆ Save' }}`,
})
export class FavoriteButtonComponent {
  readonly toggle = inject(ToggleDirective);
}
```

Also listed on the page: standalone APIs stable (the whole app), default
export unwrapping in the router, better stack traces,
and 15.2's `RouterTestingHarness` and deprecation of class guards.

## Common mistakes

- `role="button"` on an element that is not a `<button>` and only a `(click)`
  listener: a keyboard user can focus it but not press it. The component also
  listens for Enter and Space.
- `hostDirectives` only accepts **standalone** directives, and their inputs
  and outputs are not exposed unless listed.
- Using `src` instead of `ngSrc`, or leaving out `width`/`height`: the
  directive does nothing, or throws in development mode.
- Marking every image `priority`: only the largest above-the-fold image should be.
- `runInContext()` is renamed `runInInjectionContext()` in Angular 16.
