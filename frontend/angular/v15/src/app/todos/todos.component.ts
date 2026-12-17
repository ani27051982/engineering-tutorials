/**
 * Standalone todos page component with a typed reactive form that adds,
 * toggles, deletes, filters and clears todos through TodoStore.
 *
 * @author Animesh Kumar Dubey
 */
import { AsyncPipe, NgFor, NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';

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
 * Standalone: `imports` lists exactly what the template uses (the form
 * directives, NgIf/NgFor and the async pipe) instead of a SharedModule.
 */
@Component({
  selector: 'app-todos',
  standalone: true,
  imports: [ReactiveFormsModule, NgIf, NgFor, AsyncPipe],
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
  private readonly store = inject(TodoStore);

  readonly filters = FILTERS;
  readonly view$ = this.store.view$;
  /** A typed, non-nullable control: reset() goes back to ''. */
  readonly form = new FormGroup({ title: new FormControl('', { nonNullable: true }) });
  /** The validation message from the last failed add, or null. */
  error: string | null = null;

  /** Submits the form (the Add button or Enter). */
  add(): void {
    try {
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
