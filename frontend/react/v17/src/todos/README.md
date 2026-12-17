# Todos (React 17)

**Concept.** A list whose state changes through a *reducer*: the component
dispatches actions (`{ type: 'toggle', id }`) and one pure function decides
the next state. The rules (ids never reused, titles trimmed and validated)
live in the shared `logic/todos.ts`, so the reducer is a thin adapter.

| File | What it shows |
|---|---|
| `TodosPage.tsx` | `useReducer` for the list, `useState` for the form, a controlled input, `key` on list items, `aria-pressed` filter buttons |
| `todoReducer.ts` | the reducer: action union type → shared pure functions |

**React 17 idiom.** The code is the hooks code from React 16.8+, with one
visible difference: thanks to the new JSX transform, `TodosPage.tsx` does
not `import React from 'react'`; it imports only the hooks it uses.

```tsx
import { useReducer, useState, type FormEvent } from 'react'; // no default React import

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

The three updates in `onSubmit` run inside a React event handler, so React
17 batches them into one render. (Outside handlers, e.g. after an `await`,
17 does not batch; 18 does.)

**Common mistakes**

- Mutating state in the reducer (`state.todos.push(...)`): React compares
  with `Object.is`, sees the same array and skips the render.
- Throwing from a reducer for user input errors: validate in the event
  handler, where you can show a message.
- `key={index}`: after a delete, React reuses the wrong `<li>`.
- Removing `import React` but leaving `React.useState(...)` calls: with the
  new transform, `React` is no longer in scope by accident.
