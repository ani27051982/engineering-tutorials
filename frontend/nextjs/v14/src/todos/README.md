# Todos (Next.js 14)

**Concept.** Interactive state that lives only in the browser, as a Client
Component inside a Server Component page.

## Files

| File | Role |
|---|---|
| `src/app/todos/page.tsx` | The route `/todos`: a Server Component with the `<h1>` |
| `TodoApp.tsx` | `'use client'`: state (`useState`) and the add form |
| `TodoItem.tsx`, `TodoFilters.tsx` | Imported by `TodoApp`, so they are client code too |
| `src/logic/todos.ts` | Pure functions shared by every tutorial (synced, do not edit) |

## The Next.js 14 idiom (unchanged from 13)

In the App Router every component is a **Server Component** unless its file
starts with `'use client'`. The page is static markup, so it stays on the
server; only `TodoApp` and what it imports are sent as JavaScript.

```tsx
// src/app/todos/page.tsx (Server Component)
export const metadata: Metadata = { title: 'Todos' };
export default function TodosPage() {
  return (<><h1>Todos</h1><TodoApp /></>);
}

// src/todos/TodoApp.tsx
'use client';
export function TodoApp() { const [state, setState] = useState(initialTodoState); /* ... */ }
```

`'use client'` marks a boundary, not a single file: everything `TodoApp`
imports joins the client bundle, so `TodoItem` needs no directive.

## Common mistakes

- Putting `'use client'` on the page "to make hooks work": the whole page
  becomes client code. Push the directive down to the interactive leaf.
- Using `useState` in a file without `'use client'`: the build fails with
  "useState only works in Client Components".
- Mutating state arrays: React compares by reference.
- Forgetting that server HTML is visible before it is interactive: the
  input and Add button start disabled and `useHydrated()`
  (`src/layout/useHydrated.ts`) enables them once React has hydrated.
