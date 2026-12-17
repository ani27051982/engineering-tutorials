# Todos (Next.js 12)

**Concept.** Interactive state that lives only in the browser. The page has
no data fetching, so Next.js prerenders it to static HTML at build time and
React hydrates it in the browser; from then on every click is plain React.

## Files

| File | Role |
|---|---|
| `src/pages/todos.tsx` | The route `/todos` (a file in `pages/` is a route) |
| `TodoApp.tsx` | State (`useState`) and the add form |
| `TodoItem.tsx` | One `<li>`: checkbox, title, delete button |
| `TodoFilters.tsx` | All / Active / Completed with `aria-pressed` |
| `src/logic/todos.ts` | Pure functions shared by every tutorial (synced, do not edit) |

## The Next.js 12 idiom

Pages Router: the component exported by `pages/todos.tsx` is the page.
Because it exports neither `getServerSideProps` nor `getStaticProps`, the
build marks it `○ (Static)`.

```tsx
function handleSubmit(event: FormEvent<HTMLFormElement>) {
  event.preventDefault();
  try {
    setState(addTodo(state, draft)); // throws 'Title is required' for '   '
    setDraft('');
    setError(null);
  } catch (e) {
    setError((e as Error).message);   // shown in <p role="alert">
  }
}
```

## Common mistakes

- Mutating the array (`state.todos.push(...)`): React compares by reference
  and will not re-render. The logic functions always return new objects.
- Reading `localStorage` while rendering: the server has no `localStorage`,
  and the server HTML would not match the first browser render (a hydration
  error). Use an effect if you need it.
- Calling `addTodo` inside a `setState(updater)`: an updater must not throw;
  validate in the event handler first.
- Forgetting that server HTML is visible before it is interactive: the
  input and Add button start disabled and `useHydrated()`
  (`src/layout/useHydrated.ts`) enables them once React has hydrated.
