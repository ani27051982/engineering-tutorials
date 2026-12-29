# What's new in Angular 14

Angular 14.0 was released on 2 June 2022. This lesson is **standalone**:
`whats-new.component.ts` has `standalone: true`, imports its three demo
components itself, and `app-routing.module.ts` loads it with
`loadComponent`, so there is no `WhatsNewModule`. Each demo sits inside
`data-testid="whatsnew-demo"`.

| Demo | File | Feature |
|---|---|---|
| Typed forms | `demos/typed-forms-demo.component.ts` | `FormControl<string>` vs `FormControl<string \| null>`; `nonNullable` reset |
| Standalone components (developer preview) | `demos/standalone-demo.component.ts` | A standalone button imported into a standalone component |
| `Route.title` + `inject()` functions | `demos/page-title-demo.component.ts` | The router sets `document.title`; read through a plain function that calls `inject()` |

```ts
{ path: 'whats-new', title: "What's new", loadComponent: () => import('./whats-new/whats-new.component').then((m) => m.WhatsNewComponent) }

export function injectDocumentTitle(): () => string {
  const title = inject(Title);   // allowed: called from a field initializer
  return () => title.getTitle();
}
```

Also listed on the page: more extended diagnostics (14.1), protected members in
templates, `ng completion`, the experimental esbuild builder, and the 14.1/14.2
additions (`setInput()`, `CanMatch`, `NgOptimizedImage` in developer preview).

## Common mistakes

- Declaring a standalone component in an NgModule's `declarations`: it must
  go in `imports`.
- Forgetting to import what a standalone template uses (`NgIf`,
  `ReactiveFormsModule`…): there is no surrounding NgModule to provide it.
- Treating standalone APIs as stable in 14: they are a developer preview
  until Angular 15.
