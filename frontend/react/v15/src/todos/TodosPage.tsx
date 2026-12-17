/**
 * React 15 class todo page managing todos through a pure reducer called from
 * setState updaters, with validation and filters.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import { remainingLabel, validateTitle, visibleTodos, type TodoFilter, type TodoState } from '../logic/todos';
import { initialTodoState, todoReducer, type TodoAction } from './todoReducer';

const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

interface TodosPageState {
  todos: TodoState;
  title: string;
  error: string | null;
  filter: TodoFilter;
}

/**
 * The todo list as an ES6 class component.
 *
 * All state sits in `this.state` and changes only through `setState`. The
 * list changes through the pure `todoReducer`, called from an *updater
 * function* so each action starts from the latest state even when React
 * batches several updates. State lives in this component, so it resets on
 * reload (and when you leave the page), as the lesson contract asks.
 */
export class TodosPage extends Component<{}, TodosPageState> {
  // A class property instead of `this.state = ...` in a constructor.
  state: TodosPageState = { todos: initialTodoState(), title: '', error: null, filter: 'all' };

  dispatch(action: TodoAction) {
    this.setState((prev) => ({ todos: todoReducer(prev.todos, action) }));
  }

  onTitleChange = (event: React.FormEvent<HTMLInputElement>) => {
    const title = event.currentTarget.value; // read before React reuses the event
    this.setState(() => ({ title }));
  };

  onSubmit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    try {
      // Validate here, not in the reducer: the form owns the error message.
      const clean = validateTitle(this.state.title);
      this.dispatch({ type: 'add', title: clean });
      this.setState(() => ({ title: '', error: null }));
    } catch (e) {
      const message = (e as Error).message;
      this.setState(() => ({ error: message }));
    }
  };

  render() {
    const { todos, title, error, filter } = this.state;
    const shown = visibleTodos(todos, filter);
    // One root element: React 15 components cannot return a list or fragment.
    return (
      <div>
        <h1>Todos</h1>
        <form onSubmit={this.onSubmit}>
          <input
            data-testid="todo-input"
            aria-label="New todo"
            placeholder="What needs doing?"
            value={title}
            onChange={this.onTitleChange}
          />
          <button type="submit">Add</button>
        </form>
        {error && <p role="alert">{error}</p>}

        <div role="group" aria-label="Filter">
          {FILTERS.map((f) => (
            <button
              key={f.value}
              type="button"
              aria-pressed={filter === f.value}
              onClick={() => this.setState(() => ({ filter: f.value }))}
            >
              {f.label}
            </button>
          ))}
        </div>

        <ul className="todos">
          {shown.map((todo) => (
            // A stable id as key: index keys would mix up checkboxes after a delete.
            <li key={todo.id} data-testid="todo-item" className={todo.done ? 'done' : undefined}>
              <input
                type="checkbox"
                aria-label={`Toggle ${todo.title}`}
                checked={todo.done}
                onChange={() => this.dispatch({ type: 'toggle', id: todo.id })}
              />
              <span data-testid="todo-title">{todo.title}</span>
              <button type="button" onClick={() => this.dispatch({ type: 'remove', id: todo.id })}>
                Delete {todo.title}
              </button>
            </li>
          ))}
        </ul>

        <p data-testid="todo-remaining">{remainingLabel(todos)}</p>
        <button type="button" onClick={() => this.dispatch({ type: 'clearCompleted' })}>
          Clear completed
        </button>
      </div>
    );
  }
}
