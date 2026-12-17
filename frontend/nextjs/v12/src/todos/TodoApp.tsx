/**
 * Todo list app holding todos, filter and draft in browser state, with add,
 * toggle, delete and clear-completed actions.
 *
 * @author Animesh Kumar Dubey
 */
import { FormEvent, useState } from 'react';
import {
  TodoFilter,
  TodoState,
  addTodo,
  clearCompleted,
  initialTodoState,
  remainingLabel,
  removeTodo,
  toggleTodo,
  visibleTodos,
} from '@/logic/todos';
import { useHydrated } from '@/layout/useHydrated';
import { TodoFilters } from './TodoFilters';
import { TodoItem } from './TodoItem';

/**
 * The todo list. Everything lives in React state in the browser; the pure
 * functions in logic/todos.ts return a new state for every change, so each
 * `setState` call gets a new object and React re-renders.
 *
 * In the Pages Router every page component is rendered on the server first
 * (to HTML) and then hydrated in the browser, so this component must render
 * the same markup in both places: it starts from the same empty state.
 */
export function TodoApp() {
  const [state, setState] = useState<TodoState>(initialTodoState);
  const [filter, setFilter] = useState<TodoFilter>('all');
  const [draft, setDraft] = useState('');
  const [error, setError] = useState<string | null>(null);
  // Disabled in the server HTML until hydration, so nothing submits natively.
  const hydrated = useHydrated();

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    try {
      // addTodo validates (and trims) the title and throws with the message to show.
      setState(addTodo(state, draft));
      setDraft('');
      setError(null);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const visible = visibleTodos(state, filter);

  return (
    <section>
      <form onSubmit={handleSubmit} className="row">
        <input
          data-testid="todo-input"
          aria-label="New todo"
          placeholder="What needs doing?"
          value={draft}
          onChange={(e) => setDraft(e.target.value)}
          disabled={!hydrated}
        />
        <button type="submit" disabled={!hydrated}>
          Add
        </button>
      </form>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}

      <ul className="plain">
        {visible.map((todo) => (
          <TodoItem
            key={todo.id}
            todo={todo}
            onToggle={(id) => setState((s) => toggleTodo(s, id))}
            onDelete={(id) => setState((s) => removeTodo(s, id))}
          />
        ))}
      </ul>

      <div className="row">
        <span data-testid="todo-remaining">{remainingLabel(state)}</span>
        <TodoFilters value={filter} onChange={setFilter} />
        <button type="button" onClick={() => setState(clearCompleted)}>
          Clear completed
        </button>
      </div>
    </section>
  );
}
