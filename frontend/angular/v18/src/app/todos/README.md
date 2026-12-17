# Todos (Angular 18)

**Concept.** A small piece of client state with a store: the pure functions in
`core/logic/todos.ts` decide what happens, `TodoStore` keeps the current state
in signals, and components only render it and forward clicks.

## Files

| File | What it does |
|---|---|
| `todo-store.ts` | `TodoStore`: state in `signal()`, views in `computed()`, a public writable `filter` signal |
| `todos.component.ts` | The page: `[(ngModel)]="draft"` into a signal, `@if` / `@for`, `<app-notice />` when empty |
| `todo-item.component.ts` | One `<li>`: `input.required<Todo>()` and two `output()`s |
| `todo-filters.component.ts` | All / Active / Completed, a `model.required<TodoFilter>()` |
| `../shared/notice.component.ts` | A note whose `<ng-content>` has default text (new in 18) |

## The Angular 18 idiom: state that renders without zone.js

The app runs with `provideExperimentalZonelessChangeDetection()`. Nothing
patches the browser's events or timers any more; Angular renders when

- a signal read by a template changes (`store.visible()`, `draft()`, `error()`),
- a template event listener runs (`(click)`, `(ngSubmit)`),
- `markForCheck()` is called, or the `async` pipe receives a value.

This lesson's code barely changed from v17, because it already kept all
state in signals; that is the point. A plain field (`error = 'x'`) set from
a `setTimeout` would no longer show up.

```html
@for (todo of store.visible(); track todo.id) {
  <li app-todo-item [todo]="todo" (toggle)="store.toggle($event)" (remove)="store.remove($event)"></li>
} @empty {
  <li><app-notice /></li>   <!-- shows the <ng-content> default: "Nothing here yet." -->
}
```

## Common mistakes

- Keeping UI state in plain fields and updating it from a timer, a promise or
  a third-party callback: zoneless Angular does not notice. Use a signal.
- Mutating the array inside a signal instead of setting a new one.
- Tracking `@for` by `$index` when rows can be deleted.
