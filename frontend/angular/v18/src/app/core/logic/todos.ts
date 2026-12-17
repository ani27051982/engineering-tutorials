/**
 * Todo list state as pure functions: every change returns a new state and
 * leaves the old one untouched, which is what change detection (Angular
 * OnPush, React's Object.is checks) relies on.
 *
 * Generated from frontend/shared/logic: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */

export interface Todo {
  id: number;
  title: string;
  done: boolean;
}

export interface TodoState {
  todos: Todo[];
  /** Next id to hand out. Ids are never reused, so a deleted id stays dead. */
  nextId: number;
}

export type TodoFilter = 'all' | 'active' | 'completed';

export const MAX_TITLE_LENGTH = 100;

export function initialTodoState(): TodoState {
  return { todos: [], nextId: 1 };
}

/** Trims a title and checks it; throws with the message the UI shows. */
export function validateTitle(title: string): string {
  const clean = title.trim();
  if (!clean) throw new Error('Title is required');
  if (clean.length > MAX_TITLE_LENGTH) throw new Error('Title must be 100 characters or fewer');
  return clean;
}

function requireTodo(state: TodoState, id: number): Todo {
  const todo = state.todos.find((t) => t.id === id);
  if (!todo) throw new Error(`No todo with id ${id}`);
  return todo;
}

export function addTodo(state: TodoState, title: string): TodoState {
  const todo: Todo = { id: state.nextId, title: validateTitle(title), done: false };
  return { todos: [...state.todos, todo], nextId: state.nextId + 1 };
}

export function toggleTodo(state: TodoState, id: number): TodoState {
  requireTodo(state, id);
  return { ...state, todos: state.todos.map((t) => (t.id === id ? { ...t, done: !t.done } : t)) };
}

export function renameTodo(state: TodoState, id: number, title: string): TodoState {
  requireTodo(state, id);
  const clean = validateTitle(title);
  return { ...state, todos: state.todos.map((t) => (t.id === id ? { ...t, title: clean } : t)) };
}

export function removeTodo(state: TodoState, id: number): TodoState {
  requireTodo(state, id);
  return { ...state, todos: state.todos.filter((t) => t.id !== id) };
}

export function clearCompleted(state: TodoState): TodoState {
  return { ...state, todos: state.todos.filter((t) => !t.done) };
}

export function visibleTodos(state: TodoState, filter: TodoFilter): Todo[] {
  switch (filter) {
    case 'all':
      return state.todos;
    case 'active':
      return state.todos.filter((t) => !t.done);
    case 'completed':
      return state.todos.filter((t) => t.done);
    default:
      // Reachable from untyped callers (a URL, a fixture); keep the guard.
      throw new Error(`Unknown filter ${filter as string}`);
  }
}

export function remainingCount(state: TodoState): number {
  return state.todos.filter((t) => !t.done).length;
}

export function remainingLabel(state: TodoState): string {
  const n = remainingCount(state);
  return n === 1 ? '1 item left' : `${n} items left`;
}
