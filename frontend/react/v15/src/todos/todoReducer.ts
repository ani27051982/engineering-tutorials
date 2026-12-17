/**
 * The todo list's reducer: a thin adapter from actions to the shared pure
 * functions in logic/todos.ts.
 *
 * React 15 has no `useReducer`, but the idea is older than hooks (it is
 * how Redux works): the class component calls
 * `this.setState((prev) => ({ todos: todoReducer(prev.todos, action) }))`.
 *
 * @author Animesh Kumar Dubey
 */
import { addTodo, clearCompleted, initialTodoState, removeTodo, toggleTodo, type TodoState } from '../logic/todos';

/** Everything the todo screen can ask the state to do. */
export type TodoAction =
  | { type: 'add'; title: string }
  | { type: 'toggle'; id: number }
  | { type: 'remove'; id: number }
  | { type: 'clearCompleted' };

/**
 * Pure: same state + action in, same state out, no side effects, so it is
 * safe inside a `setState` updater (which React may call later, batched).
 */
export function todoReducer(state: TodoState, action: TodoAction): TodoState {
  switch (action.type) {
    case 'add':
      return addTodo(state, action.title);
    case 'toggle':
      return toggleTodo(state, action.id);
    case 'remove':
      return removeTodo(state, action.id);
    case 'clearCompleted':
      return clearCompleted(state);
  }
}

export { initialTodoState };
