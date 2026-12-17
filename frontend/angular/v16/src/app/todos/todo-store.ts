/**
 * Root todo store holding the list and filter in signals and deriving visible
 * todos and counts with computed from shared logic.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, computed, signal } from '@angular/core';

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
} from '../core/logic/todos';

/**
 * The todo list's state, held in signals (developer preview in Angular 16).
 *
 * The pure functions in core/logic do the work and return new state objects;
 * this store only keeps the current state in a `signal()` and derives views
 * with `computed()`. Before 16 the same store used a BehaviorSubject and every
 * template needed the async pipe.
 *
 * Provided in root, so the list survives navigating away and back (a reload
 * still starts empty: nothing is persisted).
 */
@Injectable({ providedIn: 'root' })
export class TodoStore {
  private readonly state = signal<TodoState>(initialTodoState());
  private readonly filterState = signal<TodoFilter>('all');

  /** The selected filter. */
  readonly filter = this.filterState.asReadonly();
  /** Todos the current filter shows. Recomputed only when state or filter change. */
  readonly visible = computed(() => visibleTodos(this.state(), this.filterState()));
  /** "2 items left". */
  readonly remainingLabel = computed(() => remainingLabel(this.state()));
  /** Whether "Clear completed" has anything to do. */
  readonly hasCompleted = computed(() => this.state().todos.some((t) => t.done));
  /** Every todo, regardless of the filter. */
  readonly all = computed(() => this.state().todos);

  /**
   * Adds a todo. Returns the validation message when the title is rejected,
   * or null on success, so the component can show it in its alert.
   */
  add(title: string): string | null {
    try {
      this.state.update((s) => addTodo(s, title));
      return null;
    } catch (e) {
      return (e as Error).message;
    }
  }

  /** Flips a todo between done and not done. */
  toggle(id: number): void {
    this.state.update((s) => toggleTodo(s, id));
  }

  /** Deletes a todo. */
  remove(id: number): void {
    this.state.update((s) => removeTodo(s, id));
  }

  /** Deletes every done todo. */
  clearCompleted(): void {
    this.state.update(clearCompleted);
  }

  /** Changes which todos `visible` returns. */
  setFilter(filter: TodoFilter): void {
    this.filterState.set(filter);
  }
}
