/**
 * Root todo store holding the list and a writable filter signal, deriving
 * visible todos and counts with computed from shared logic.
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
 * The todo list's state, held in signals (signal() and computed() are stable;
 * with zoneless change detection they are also what triggers rendering). The pure functions in core/logic do the work and return new
 * state objects; this store keeps the current one.
 *
 * Provided in root, so the list survives navigating away and back (a reload
 * still starts empty: nothing is persisted).
 */
@Injectable({ providedIn: 'root' })
export class TodoStore {
  private readonly state = signal<TodoState>(initialTodoState());

  /**
   * The selected filter. Public and writable on purpose: the filter bar binds
   * to it with `[(filter)]="store.filter"`, two-way binding straight into a
   * signal (17.2).
   */
  readonly filter = signal<TodoFilter>('all');
  /** Todos the current filter shows. */
  readonly visible = computed(() => visibleTodos(this.state(), this.filter()));
  /** "2 items left". */
  readonly remainingLabel = computed(() => remainingLabel(this.state()));
  /** Whether "Clear completed" has anything to do. */
  readonly hasCompleted = computed(() => this.state().todos.some((t) => t.done));
  /** Every todo, regardless of the filter. */
  readonly all = computed(() => this.state().todos);

  /** Adds a todo; returns the validation message, or null on success. */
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
}
