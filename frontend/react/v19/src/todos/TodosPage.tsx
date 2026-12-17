/**
 * Todo page that adds todos through an async Action with useOptimistic showing
 * pending items while the todo API saves them.
 *
 * @author Animesh Kumar Dubey
 */
import { startTransition, useOptimistic, useReducer, useState, type FormEvent } from 'react';
import { remainingLabel, validateTitle, visibleTodos, type Todo, type TodoFilter } from '../logic/todos';
import { todoApi as defaultTodoApi, type TodoApi } from './todoApi';
import { initialTodoState, todoReducer } from './todoReducer';

const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

/** A todo on screen: saved ones have an id; optimistic ones are still being saved. */
type ShownTodo = Todo & { pending?: boolean };

/** Props exist only so tests can inject a fake API; the app uses the default. */
export interface TodosPageProps {
  todoApi?: TodoApi;
}

/**
 * The todo list, React 19 style.
 *
 * Adding a todo is an **Action**: an async function run inside
 * `startTransition`. It shows the todo at once with **`useOptimistic`**
 * (greyed out), saves it, then commits it to the real state; when the
 * action ends React drops the optimistic copy, and the real todo is already
 * there.
 *
 * Why `onSubmit` + `startTransition` here and `<form action>` on the
 * sign-in page? Both create an Action. `<form action>` also *resets the
 * form when the action finishes*; for a list you add to quickly, that
 * reset would land while the next title is being typed. So this form keeps
 * a controlled input that is cleared at once, and starts the action itself.
 */
export function TodosPage({ todoApi = defaultTodoApi }: TodosPageProps) {
  const [state, dispatch] = useReducer(todoReducer, undefined, initialTodoState);
  const [draft, setDraft] = useState('');
  const [filter, setFilter] = useState<TodoFilter>('all');
  const [error, setError] = useState<string | null>(null);

  const [optimisticTodos, addOptimistic] = useOptimistic<ShownTodo[], string>(state.todos, (todos, title) => [
    ...todos,
    // Negative ids never collide with real ones (those start at 1).
    { id: -(todos.length + 1), title, done: false, pending: true },
  ]);

  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    let title: string;
    try {
      title = validateTitle(draft);
    } catch (e) {
      setError((e as Error).message);
      return;
    }
    // Urgent updates: the input clears and the error goes at once.
    setError(null);
    setDraft('');
    // The Action: React 19's startTransition accepts an async function.
    startTransition(async () => {
      addOptimistic(title); // shown now, greyed out
      await todoApi.save(title);
      // State updates after an `await` must be wrapped in startTransition
      // again to stay part of the action (a known React 19 limitation).
      startTransition(() => dispatch({ type: 'add', title }));
    });
  }

  // Filters apply to the optimistic list, so a pending todo shows under All/Active.
  const shown = visibleTodos({ todos: optimisticTodos, nextId: state.nextId }, filter) as ShownTodo[];
  return (
    <>
      <title>Todos · React 19 tutorial</title>
      <h1>Todos</h1>
      <form onSubmit={onSubmit}>
        <input
          data-testid="todo-input"
          aria-label="New todo"
          placeholder="What needs doing?"
          value={draft}
          onChange={(e) => setDraft(e.target.value)}
        />
        {/* Never disabled while saving: you can add the next todo straight away. */}
        <button type="submit">Add</button>
      </form>
      {error && <p role="alert">{error}</p>}

      <div role="group" aria-label="Filter">
        {FILTERS.map((f) => (
          <button key={f.value} type="button" aria-pressed={filter === f.value} onClick={() => setFilter(f.value)}>
            {f.label}
          </button>
        ))}
      </div>

      <ul className="todos">
        {shown.map((todo) => (
          <li
            key={todo.id}
            data-testid="todo-item"
            className={[todo.done && 'done', todo.pending && 'pending'].filter(Boolean).join(' ') || undefined}
            aria-busy={todo.pending || undefined}
          >
            <input
              type="checkbox"
              aria-label={`Toggle ${todo.title}`}
              checked={todo.done}
              disabled={todo.pending}
              onChange={() => dispatch({ type: 'toggle', id: todo.id })}
            />
            <span data-testid="todo-title">{todo.title}</span>
            <button type="button" disabled={todo.pending} onClick={() => dispatch({ type: 'remove', id: todo.id })}>
              Delete {todo.title}
            </button>
          </li>
        ))}
      </ul>

      <p data-testid="todo-remaining">{remainingLabel(state)}</p>
      <button type="button" onClick={() => dispatch({ type: 'clearCompleted' })}>
        Clear completed
      </button>
    </>
  );
}
