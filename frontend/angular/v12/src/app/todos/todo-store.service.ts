/**
 * Todo store service that keeps the list and filter in BehaviorSubjects and
 * exposes a combined view model built from shared logic.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable } from '@angular/core';
import { BehaviorSubject, combineLatest, Observable } from 'rxjs';
import { map } from 'rxjs/operators';

import {
  addTodo,
  clearCompleted,
  initialTodoState,
  remainingLabel,
  removeTodo,
  Todo,
  TodoFilter,
  TodoState,
  toggleTodo,
  visibleTodos,
} from '../core/logic/todos';

/** Everything the todos template renders, derived in one place. */
export interface TodosView {
  visible: Todo[];
  filter: TodoFilter;
  remainingLabel: string;
  total: number;
}

/**
 * Holds the todo list in memory (a reload starts empty, as the contract asks).
 *
 * The "store" is a BehaviorSubject: it always has a current value, and every
 * subscriber gets that value first. The pure functions in core/logic do the
 * actual work and return new state objects, so OnPush components re-render
 * exactly when the state changes.
 */
@Injectable({ providedIn: 'root' })
export class TodoStore {
  private readonly state = new BehaviorSubject<TodoState>(initialTodoState());
  private readonly filter = new BehaviorSubject<TodoFilter>('all');

  /** The view model for the template, recomputed whenever state or filter change. */
  readonly view$: Observable<TodosView> = combineLatest([this.state, this.filter]).pipe(
    map(([state, filter]) => ({
      visible: visibleTodos(state, filter),
      filter,
      remainingLabel: remainingLabel(state),
      total: state.todos.length,
    })),
  );

  /** Adds a todo. Throws the validateTitle error (the UI shows its message). */
  add(title: string): void {
    // addTodo throws before we call next(), so a rejected title leaves the state alone.
    this.state.next(addTodo(this.state.value, title));
  }

  /** Flips a todo between done and not done. */
  toggle(id: number): void {
    this.state.next(toggleTodo(this.state.value, id));
  }

  /** Deletes a todo; its id is never handed out again. */
  remove(id: number): void {
    this.state.next(removeTodo(this.state.value, id));
  }

  /** Deletes every done todo. */
  clearCompleted(): void {
    this.state.next(clearCompleted(this.state.value));
  }

  /** Chooses which todos the list shows. */
  setFilter(filter: TodoFilter): void {
    this.filter.next(filter);
  }
}
