# What's new in Angular 13

Angular 13.0 was released on 3 November 2021. This lesson is a feature
NgModule (`whats-new.module.ts`) declaring `WhatsNewComponent` and two demo
components, each inside `data-testid="whatsnew-demo"`.

| Demo | File | Feature |
|---|---|---|
| Dynamic components | `demos/dynamic-component-demo.component.ts`, `demos/greeting-card.component.ts` | `ViewContainerRef.createComponent(Component)`: no `ComponentFactoryResolver` |
| RxJS 7 promises | `demos/rxjs-promise-demo.component.ts` | `firstValueFrom` / `lastValueFrom` replace `toPromise()` |

```ts
// Angular 12
const factory = this.resolver.resolveComponentFactory(GreetingCardComponent);
this.host.createComponent(factory);
// Angular 13
const ref = this.host.createComponent(GreetingCardComponent);
ref.instance.index = 1;
```

Listed on the page but not demoable: View Engine removed, the new Angular
Package Format (partial Ivy, `.mjs`, no UMD), IE11 support dropped,
persistent build cache, TestBed teardown on by default.

## Common mistakes

- Keeping `ComponentFactoryResolver` and `entryComponents`: both are
  unnecessary with Ivy (the resolver is deprecated in 13).
- Forgetting `{ read: ViewContainerRef, static: true }` on the `@ViewChild`:
  without `read` you get an `ElementRef`, without `static` it is undefined
  in `ngOnInit`.
- `await lastValueFrom(source)` on a stream that never completes waits forever;
  use `firstValueFrom` for "the next value".
