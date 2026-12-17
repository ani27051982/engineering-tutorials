/**
 * Todo page using useReducer for the list and useState for the form, with
 * validation, filters and clear completed.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useReducer, useState, type FormEvent } from 'react';
import { remainingLabel, validateTitle, visibleTodos, type TodoFilter } from '../logic/todos';
import { initialTodoState, todoReducer } from './todoReducer';

const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

/**
 * The todo list: `useReducer` for the list, `useState` for the form.
 *
 * State lives in this component, so it resets on reload (and when you leave
 * the page), exactly as the lesson contract asks.
 */
export function TodosPage() {
  // The third argument is a lazy initialiser: called once, not every render.
  const [state, dispatch] = useReducer(todoReducer, undefined, initialTodoState);
  const [title, setTitle] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState<TodoFilter>('all');

  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    try {
      // Validate here, not in the reducer: a reducer must not throw for
      // user mistakes, and the form owns the error message.
      const clean = validateTitle(title);
      dispatch({ type: 'add', title: clean });
      setTitle('');
      setError(null);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const todos = visibleTodos(state, filter);
  return (
    <>
      <h1>Todos</h1>
      <form onSubmit={onSubmit}>
        <input
          data-testid="todo-input"
          aria-label="New todo"
          placeholder="What needs doing?"
          value={title}
          onChange={(e) => setTitle(e.target.value)}
        />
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
        {todos.map((todo) => (
          // A stable id as key: index keys would mix up checkboxes after a delete.
          <li key={todo.id} data-testid="todo-item" className={todo.done ? 'done' : undefined}>
            <input
              type="checkbox"
              aria-label={`Toggle ${todo.title}`}
              checked={todo.done}
              onChange={() => dispatch({ type: 'toggle', id: todo.id })}
            />
            <span data-testid="todo-title">{todo.title}</span>
            <button type="button" onClick={() => dispatch({ type: 'remove', id: todo.id })}>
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
