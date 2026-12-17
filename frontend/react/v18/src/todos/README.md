# Todos (React 18)

**Concept.** A list whose state changes through a *reducer*: the component
dispatches actions (`{ type: 'toggle', id }`) and one pure function decides
the next state. The rules themselves (ids are never reused, titles are
trimmed and validated) live in the shared `logic/todos.ts`, so the reducer
is a thin adapter.

| File | What it shows |
|---|---|
| `TodosPage.tsx` | `useReducer` for the list, `useState` for the form, a controlled input, `key` on list items, `aria-pressed` filter buttons |
| `todoReducer.ts` | the reducer: action union type → shared pure functions |

**React 18 idiom.** Nothing about `useReducer` changed in 18, but two
things matter more now. StrictMode calls reducers twice in development, so
they must be pure (the shared functions never mutate). And state updates
from any source are batched, so `dispatch(...)` + `setTitle('')` +
`setError(null)` always produce one render.

```tsx
const [state, dispatch] = useReducer(todoReducer, undefined, initialTodoState);

function onSubmit(event: FormEvent<HTMLFormElement>) {
  event.preventDefault();
  try {
    dispatch({ type: 'add', title: validateTitle(title) });
    setTitle('');
    setError(null);
  } catch (e) {
    setError((e as Error).message); // shown in role="alert"
  }
}
```

**Common mistakes**

- Mutating state in the reducer (`state.todos.push(...)`): React compares
  with `Object.is`, sees the same array and skips the render.
- Throwing from a reducer for user input errors: validate in the event
  handler, where you can show a message.
- `key={index}`: after a delete, React reuses the wrong `<li>` and its
  checkbox state. Use the todo's id.
- Calling `useReducer(todoReducer, initialTodoState())`: the initial state
  is built on every render and thrown away. Pass the initialiser as the
  third argument instead.
