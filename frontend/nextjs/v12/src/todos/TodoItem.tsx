/**
 * Single todo row with a completion checkbox, the title and a delete button.
 *
 * @author Animesh Kumar Dubey
 */
import type { Todo } from '@/logic/todos';

/** Props for one row of the list. */
export interface TodoItemProps {
  todo: Todo;
  onToggle: (id: number) => void;
  onDelete: (id: number) => void;
}

/** One todo: checkbox, title and delete button. A done todo gets the class `done`. */
export function TodoItem({ todo, onToggle, onDelete }: TodoItemProps) {
  return (
    <li data-testid="todo-item" className={todo.done ? 'done' : undefined}>
      <input
        type="checkbox"
        checked={todo.done}
        onChange={() => onToggle(todo.id)}
        aria-label={`Toggle ${todo.title}`}
      />{' '}
      <span data-testid="todo-title">{todo.title}</span>{' '}
      <button type="button" onClick={() => onDelete(todo.id)} aria-label={`Delete ${todo.title}`}>
        Delete
      </button>
    </li>
  );
}
