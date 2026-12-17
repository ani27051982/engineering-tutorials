/**
 * Todos page component with a typed non-nullable form that adds, toggles,
 * deletes, filters and clears todos through TodoStore.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { FormControl, FormGroup } from '@angular/forms';

import { Todo, TodoFilter } from '../core/logic/todos';
import { TodoStore } from './todo-store.service';

/** The three filter buttons, in the order they are shown. */
export const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

/**
 * The todo list page. The component only wires the template to TodoStore;
 * the rules (trimming, the 100-character limit, unique ids) live in the
 * shared logic.
 *
 * OnPush: Angular re-renders this component only when an input changes, an
 * event fires in its template, or the async pipe receives a new value.
 */
@Component({
  selector: 'app-todos',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Todos</h1>
    <form [formGroup]="form" (ngSubmit)="add()" class="todo-form">
      <input
        data-testid="todo-input"
        formControlName="title"
        aria-label="New todo"
        placeholder="What needs doing?"
        autocomplete="off"
      />
      <button type="submit">Add</button>
    </form>
    <p role="alert" class="error" *ngIf="error">{{ error }}</p>

    <ng-container *ngIf="view$ | async as view">
      <ul class="todo-list">
        <li *ngFor="let todo of view.visible; trackBy: trackById" data-testid="todo-item" [class.done]="todo.done">
          <input type="checkbox" [checked]="todo.done" (change)="toggle(todo.id)" [attr.aria-label]="'Toggle ' + todo.title" />
          <span data-testid="todo-title">{{ todo.title }}</span>
          <button type="button" (click)="remove(todo.id)" [attr.aria-label]="'Delete ' + todo.title">Delete</button>
        </li>
      </ul>
      <p class="todo-footer">
        <span data-testid="todo-remaining">{{ view.remainingLabel }}</span>
        <button
          *ngFor="let f of filters"
          type="button"
          [attr.aria-pressed]="view.filter === f.value"
          (click)="setFilter(f.value)"
        >{{ f.label }}</button>
        <button type="button" (click)="clearCompleted()">Clear completed</button>
      </p>
    </ng-container>
  `,
})
export class TodosComponent {
  // inject() in a field initializer (Angular 14) replaces constructor injection.
  private readonly store = inject(TodoStore);

  readonly filters = FILTERS;
  readonly view$ = this.store.view$;
  /**
   * A typed reactive form (Angular 14): `title` is a `FormControl<string>`.
   * `nonNullable` makes reset() go back to the initial '' instead of null,
   * so the type does not need `| null`.
   */
  readonly form = new FormGroup({ title: new FormControl('', { nonNullable: true }) });
  /** The validation message from the last failed add, or null. */
  error: string | null = null;

  /** Submits the form (the Add button or Enter). */
  add(): void {
    try {
      // getRawValue() is fully typed: { title: string }.
      this.store.add(this.form.getRawValue().title);
      this.form.reset();
      this.error = null;
    } catch (e) {
      this.error = (e as Error).message;
    }
  }

  toggle(id: number): void {
    this.store.toggle(id);
  }

  remove(id: number): void {
    this.store.remove(id);
  }

  clearCompleted(): void {
    this.store.clearCompleted();
  }

  setFilter(filter: TodoFilter): void {
    this.store.setFilter(filter);
  }

  /** Lets *ngFor keep each `<li>` when the array is replaced by a new one. */
  trackById(_index: number, todo: Todo): number {
    return todo.id;
  }
}
