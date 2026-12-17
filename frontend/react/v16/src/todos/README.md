# Todos (React 16)

**Concept.** A list whose state changes through a *reducer*: the component
dispatches actions (`{ type: 'toggle', id }`) and one pure function decides
the next state. The rules (ids never reused, titles trimmed and validated)
live in the shared `logic/todos.ts`, so the reducer is a thin adapter.

| File | What it shows |
|---|---|
| `TodosPage.tsx` | a function component with hooks: `useReducer` for the list, `useState` for the form, a controlled input, `key` on list items, `aria-pressed` filters |
| `todoReducer.ts` | the reducer: action union type → shared pure functions |

**React 16 idiom: hooks (16.8).** Before hooks this page had to be a
class (see `../v15`): `this.state`, `this.setState(updater)`, and methods
bound in the constructor. With hooks it is a function, and each piece of
state is declared where it is used. The classic JSX runtime still needs
`React` in scope:

```tsx
import React, { useReducer, useState, type FormEvent } from 'react';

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

- Calling a hook inside an `if` or a loop: hooks are matched by call order,
  so they must run unconditionally at the top of the component.
- Mutating state in the reducer (`state.todos.push(...)`): React bails out
  because the array is the same object.
- Throwing from a reducer for user input errors: validate in the handler.
- `key={index}`: after a delete, React reuses the wrong `<li>`.
- Forgetting `import React` with the classic runtime:
  "React is not defined" at run time.
