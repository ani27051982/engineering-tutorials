# Todos (Angular 13)

**Concept.** A component that owns no business rules: it renders state from a
store service and forwards user actions to it. The rules (trim, 100-character
limit, ids never reused) are the pure functions in `core/logic/todos.ts`.

## Files

| File | Role |
|---|---|
| `todos.module.ts` | Lazy feature NgModule: declares the component, imports `SharedModule`, one `forChild` route |
| `todo-store.service.ts` | `TodoStore`: two `BehaviorSubject`s (state, filter) combined into one `view$` |
| `todos.component.ts` | The page: reactive form, list, filters, `OnPush` + `async` pipe |

## The Angular 13 idiom

- **NgModules.** The component is *declared* in `TodosModule`; it can only use
  what that module imports (here: `SharedModule`, which re-exports
  `CommonModule` and `ReactiveFormsModule`).
- **Untyped reactive forms.** `new FormControl('')` is a `FormControl` of `any`;
  `form.value.title` is `any`.
- **Store service with `BehaviorSubject`** and `ChangeDetectionStrategy.OnPush`.
- **RxJS 7 imports**: operators come from `'rxjs'` itself (`import { combineLatest, map } from 'rxjs'`), no more `'rxjs/operators'`.

```ts
readonly view$ = combineLatest([this.state, this.filter]).pipe(
  map(([state, filter]) => ({ visible: visibleTodos(state, filter), filter, remainingLabel: remainingLabel(state), total: state.todos.length })),
);

add(title: string): void {
  this.state.next(addTodo(this.state.value, title)); // throws before next() on a bad title
}
```

```html
<ng-container *ngIf="view$ | async as view">
  <li *ngFor="let todo of view.visible; trackBy: trackById" [class.done]="todo.done">…</li>
</ng-container>
```

## Common mistakes

- Mutating the array (`state.todos.push(...)`) instead of returning a new
  state: `OnPush` and `async` never notice, and the list does not update.
- `form.reset()` on an untyped control sets it to `null`, not `''`; pass the
  value you want (`reset({ title: '' })`). Angular 14's `nonNullable` fixes this.
- Forgetting `trackBy`: every state change recreates every `<li>`, losing focus.
- `[aria-pressed]="x"` does not compile ("Can't bind to 'aria-pressed'"):
  ARIA attributes need an attribute binding, `[attr.aria-pressed]="x"`.
