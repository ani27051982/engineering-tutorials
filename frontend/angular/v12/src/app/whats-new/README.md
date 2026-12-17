# What's new in Angular 12

Angular 12.0 was released on 12 May 2021. This lesson is a feature NgModule
(`whats-new.module.ts`) declaring `WhatsNewComponent` and three demo
components, each inside `data-testid="whatsnew-demo"`.

| Demo | File | Feature |
|---|---|---|
| Nullish coalescing | `demos/nullish-demo.component.ts` | `??` in templates: falls back only for `null`/`undefined`, unlike `\|\|` |
| min / max validators | `demos/min-max-demo.component.ts` | `MinValidator` / `MaxValidator` directives for template-driven forms |
| HttpContext | `demos/http-context-demo.component.ts` | Per-request metadata for interceptors (`HttpContextToken`) |

```ts
export const REQUEST_LABEL = new HttpContextToken<string>(() => 'app');
this.http.get(PRODUCTS_URL, { context: new HttpContext().set(REQUEST_LABEL, "what's new demo") });
// in the interceptor:
req.context.get(REQUEST_LABEL);
```

Not demoable on a page, but true of this project: Ivy everywhere (View
Engine deprecated), strict mode by default in `ng new`, `ng build` is a
production build by default, Webpack 5, inline critical CSS, IE11 deprecated.

## Common mistakes

- Using `||` for defaults in templates and losing legitimate `0`/`''` values.
- Encoding interceptor flags as fake headers or URL parameters: use `HttpContext`.
- Expecting `min`/`max` to validate a text input: the directives only apply
  to `<input type="number">`.
