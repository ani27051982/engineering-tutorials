# Todos (Angular 19)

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
| `../shared/notice.component.ts` | A note whose `<ng-content>` has default text |

## The Angular 19 idiom: standalone by default, signal APIs stable

```ts
@Component({
  selector: 'li[app-todo-item]',   // no `standalone: true` any more
  ...
})
export class TodoItemComponent {
  readonly todo = input.required<Todo>();
  readonly toggle = output<number>();
}
```

In 19 every component, directive and pipe is standalone unless it says
`standalone: false`, so the flag disappeared from the whole project.
`input()`, `output()`, `model()` and signal queries are stable, so this
lesson no longer relies on any developer-preview API.

## Common mistakes

- Adding `standalone: false` to a component and forgetting to declare it in
  an NgModule (or the reverse: declaring a standalone component in one).
- Reading a signal input without calling it (`todo.title`).
- Tracking `@for` by `$index` when rows can be deleted.
- Keeping UI state in plain fields: the app is zoneless, so they do not render.
