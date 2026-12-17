# Todos (React 15)

**Concept.** A list whose state changes through a *reducer*: one pure
function (`todoReducer`) decides the next list from the current one and an
action (`{ type: 'toggle', id }`). The rules themselves (ids are never
reused, titles are trimmed and validated) live in the shared
`logic/todos.ts`. React 15 has no `useReducer`, so a class component holds
the state and feeds the reducer from `setState`.

| File | What it shows |
|---|---|
| `TodosPage.tsx` | an ES6 class with `state` as a class property, `setState` with updater functions, a controlled input, `key` on list items, `aria-pressed` filter buttons, one root `<div>` |
| `todoReducer.ts` | the reducer: action union type → shared pure functions |

**React 15 idiom.**

```tsx
export class TodosPage extends Component<{}, TodosPageState> {
  state: TodosPageState = { todos: initialTodoState(), title: '', error: null, filter: 'all' };

  dispatch(action: TodoAction) {
    // Updater function: starts from the latest state, even when batched.
    this.setState((prev) => ({ todos: todoReducer(prev.todos, action) }));
  }

  onTitleChange = (event: React.FormEvent<HTMLInputElement>) => {
    const title = event.currentTarget.value; // read now: the event object is pooled
    this.setState(() => ({ title }));
  };
  ...
  render() {
    return <div>...</div>; // exactly one root element before React 16
  }
}
```

`setState` merges the object you return into the state (shallowly), so
`{ title: '' }` leaves `todos` and `filter` alone. Inside a React event
handler several `setState` calls are batched into one render.

**Common mistakes**

- `this.setState({ todos: todoReducer(this.state.todos, action) })` twice
  in one handler: both read the same old `this.state`, so the first change
  is lost. Use the updater form.
- Mutating state (`this.state.todos.push(...)` then `forceUpdate()`):
  `PureComponent`s below compare by reference and will not update.
- `onClick={this.toggle}` with a prototype method: unbound `this`. Use a
  class-property arrow function or bind in the constructor.
- Returning sibling elements from `render` (`return [<h1/>, <form/>]` or
  fragments): React 15 throws; wrap them.
- `key={index}`: after a delete React reuses the wrong `<li>` and its
  checkbox state. Use the todo's id.
