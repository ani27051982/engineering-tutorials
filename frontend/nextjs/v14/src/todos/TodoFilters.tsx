/**
 * All, Active and Completed filter toggle buttons for the todo list, marking
 * the selected one with aria-pressed.
 *
 * @author Animesh Kumar Dubey
 */
import type { TodoFilter } from '@/logic/todos';

const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

/** The All / Active / Completed toggle buttons; the selected one is aria-pressed. */
export function TodoFilters({ value, onChange }: { value: TodoFilter; onChange: (filter: TodoFilter) => void }) {
  return (
    <div className="row" role="group" aria-label="Filter todos">
      {FILTERS.map((f) => (
        <button key={f.value} type="button" aria-pressed={value === f.value} onClick={() => onChange(f.value)}>
          {f.label}
        </button>
      ))}
    </div>
  );
}
