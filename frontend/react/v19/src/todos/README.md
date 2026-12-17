# Todos (React 19)

**Concept.** A list whose state changes through a *reducer* (`useReducer`
over the shared pure functions in `logic/todos.ts`), with adding done by an
async **Action**: the todo is "saved" by a fake server and shown at once
with **`useOptimistic`** while the save runs.

| File | What it shows |
|---|---|
| `TodosPage.tsx` | `startTransition(async () => ...)` as an Action, `useOptimistic` pending todos (greyed, `aria-busy`), `startTransition` again after `await`, a controlled input, `key` on list items, `aria-pressed` filters |
| `todoApi.ts` | a stand-in for a backend: `save(title)` resolves after a short delay |
| `todoReducer.ts` | the reducer: action union type → shared pure functions (unchanged from v18) |

**React 19 idiom.** An Action is any async function run in a transition.
React tracks it as pending until it settles, and `useOptimistic` shows a
temporary value for exactly that long:

```tsx
const [optimisticTodos, addOptimistic] = useOptimistic(state.todos, (todos, title: string) => [
  ...todos,
  { id: -(todos.length + 1), title, done: false, pending: true },
]);

function onSubmit(event: FormEvent<HTMLFormElement>) {
  event.preventDefault();
  const title = validateTitle(draft);   // errors → setError, return
  setDraft('');                          // urgent: the input clears now
  startTransition(async () => {
    addOptimistic(title);                // shown now, greyed out
    await todoApi.save(title);
    startTransition(() => dispatch({ type: 'add', title })); // the real todo
  });
}
```

When the action finishes React drops the optimistic copy; by then the real
todo is in the reducer state, so nothing flickers. If the save threw, the
optimistic todo would simply disappear.

**Why not `<form action>` here?** The sign-in page uses it, and it is the
shortest way to write an Action-backed form. But React *resets the form
when the action finishes*. For a list you add to quickly, that reset would
land while the next title is being typed, so this form keeps a controlled
input that it clears itself, and starts the Action from `onSubmit`.

Toggling, deleting, filters and "Clear completed" stay ordinary
synchronous `dispatch` calls: not every update needs to be an Action.
A pending todo's checkbox and delete button are disabled until it is saved.

**Common mistakes**

- Calling `dispatch` (or any `setState`) after the `await` without
  `startTransition`: the update is no longer part of the action, so the
  optimistic and real todo can both show for a moment.
- Calling the `useOptimistic` setter outside an action or transition:
  React warns and the value snaps straight back.
- Putting the input's own `setDraft('')` inside the transition: the input
  then keeps the old text until the save finishes.
- Mutating state in the reducer (`state.todos.push(...)`): React sees the
  same array and skips the render.
- `key={index}`: after a delete React reuses the wrong `<li>`. Use the id
  (negative temporary ids keep optimistic items distinct).
