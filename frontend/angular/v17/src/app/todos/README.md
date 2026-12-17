# Todos (Angular 17)

**Concept.** A small piece of client state with a store: the pure functions in
`core/logic/todos.ts` decide what happens, `TodoStore` keeps the current state
in signals, and components only render it and forward clicks.

## Files

| File | What it does |
|---|---|
| `todo-store.ts` | `TodoStore`: state in `signal()`, views in `computed()`, a public writable `filter` signal |
| `todos.component.ts` | The page: `[(ngModel)]="draft"` into a signal, `@if` for the alert, `@for ... track` for the list |
| `todo-item.component.ts` | One `<li>`: `input.required<Todo>()` and two `output()`s |
| `todo-filters.component.ts` | All / Active / Completed, a `model.required<TodoFilter>()` |

## The Angular 17 idioms

Built-in control flow replaces the structural directives:

```html
@for (todo of store.visible(); track todo.id) {
  <li app-todo-item [todo]="todo" (toggle)="store.toggle($event)" (remove)="store.remove($event)"></li>
} @empty {
  <li class="muted">Nothing to show.</li>
}
```

Signal-based component APIs (developer preview in 17.1 to 17.3):

```ts
readonly todo = input.required<Todo>();      // read with todo()
readonly toggle = output<number>();          // no EventEmitter
readonly filter = model.required<TodoFilter>(); // two-way: [(filter)]="store.filter"
```

Since 17.2 `[(filter)]="store.filter"` and `[(ngModel)]="draft"` write straight
into a `WritableSignal`, so v16's `[ngModel]="draft()" (ngModelChange)="draft.set($event)"`
pair is gone.

## Common mistakes

- Forgetting the parentheses on a signal input in the template (`todo.title`
  instead of `todo().title`).
- Tracking by `$index` in `@for` when items can be removed: the DOM of the
  wrong row is reused. Track a stable id.
- Trying to `set()` an `input()`: inputs are read-only; use `model()` when the
  child must change the value.
- Testing a form without running change detection between typing and
  submitting (see `tests/unit/todos.component.spec.ts`).
