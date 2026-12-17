# Todos (Angular 14)

**Concept.** A component that owns no business rules: it renders state from a
store service and forwards user actions to it. The rules (trim, 100-character
limit, ids never reused) are the pure functions in `core/logic/todos.ts`.

## Files

| File | Role |
|---|---|
| `todos.module.ts` | Lazy feature NgModule: declares the component, imports `SharedModule`, one `forChild` route |
| `todo-store.service.ts` | `TodoStore`: two `BehaviorSubject`s (state, filter) combined into one `view$` |
| `todos.component.ts` | The page: typed reactive form, list, filters, `OnPush` + `async` pipe |

## The Angular 14 idiom

- **Typed, non-nullable form control.** `new FormControl('', { nonNullable: true })`
  is a `FormControl<string>`: `form.getRawValue().title` is a `string`, and
  `form.reset()` goes back to `''`, never `null`.
- **`inject()` in a field initializer** instead of a constructor parameter.
- Still an NgModule (`TodosModule`) and a `BehaviorSubject` store with `OnPush`.

```ts
private readonly store = inject(TodoStore);
readonly form = new FormGroup({ title: new FormControl('', { nonNullable: true }) });

add(): void {
  try {
    this.store.add(this.form.getRawValue().title); // string, not any
    this.form.reset();                              // back to ''
    this.error = null;
  } catch (e) {
    this.error = (e as Error).message;
  }
}
```

## Common mistakes

- Reading `form.value.title`: in a typed form it is `string | undefined`
  (`value` leaves out disabled controls); use `getRawValue()` when you want all of them.
- Forgetting `nonNullable`: the control type becomes `FormControl<string | null>`
  and `reset()` sets `null`.
- Mutating the state array instead of returning a new state: `OnPush` and
  `async` never notice.
- `[aria-pressed]="x"` does not compile; ARIA needs `[attr.aria-pressed]="x"`.
