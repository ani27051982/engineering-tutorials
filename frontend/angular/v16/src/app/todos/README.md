# Todos (Angular 16)

**Concept.** A small piece of client state with a store: the pure functions in
`core/logic/todos.ts` decide what happens, a service keeps the current state,
and components only render it and forward clicks.

## Files

| File | What it does |
|---|---|
| `todo-store.ts` | `TodoStore`: the state in a `signal()`, views derived with `computed()` |
| `todos.component.ts` | The page: the add form (draft title and error as signals) and the list |
| `todo-item.component.ts` | One `<li>`: attribute selector `li[app-todo-item]`, required `todo` input |
| `todo-filters.component.ts` | All / Active / Completed buttons with `aria-pressed` |

## The Angular 16 idiom: a store built on signals

```ts
private readonly state = signal<TodoState>(initialTodoState());
readonly visible = computed(() => visibleTodos(this.state(), this.filterState()));

add(title: string) { this.state.update((s) => addTodo(s, title)); }
```

Templates read `store.visible()` directly: no `async` pipe, no subscription.
Reading a signal in an `OnPush` template registers it, so the view is checked
again when the signal changes. `computed()` caches its value until a signal it
read changes, so calling `visible()` twice does not filter twice.

Also new here: `@Input({ required: true }) todo!: Todo` (16.0) turns a missing
`[todo]` binding into a compile error, and `<app-todo-filters ... />` uses a
self-closing component tag (15.1+).

## Common mistakes

- Mutating the array inside a signal (`state().todos.push(...)`): the signal
  does not notice. Always `set`/`update` with a new object (the logic does).
- Forgetting the parentheses: `{{ store.visible }}` prints the function.
- Using an element selector for a list row: `<ul><app-todo-item>` puts an
  unknown element between `<ul>` and `<li>`.
- Testing a form without running change detection between typing and
  submitting (see `tests/unit/todos.component.spec.ts`): with zone.js the
  browser does it for you, a test does not.
