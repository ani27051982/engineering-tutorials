/**
 * Standalone todos page that keeps the draft title in a signal and renders
 * filter and item child components from the signal store.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor, NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { TodoFilter } from '../core/logic/todos';
import { TodoFiltersComponent } from './todo-filters.component';
import { TodoItemComponent } from './todo-item.component';
import { TodoStore } from './todo-store';

/**
 * The todo page. It owns only the form (the draft title and its error); the
 * list itself lives in TodoStore. Every value the template reads is a signal,
 * so OnPush change detection is all this component needs.
 */
@Component({
  selector: 'app-todos',
  standalone: true,
  imports: [NgFor, NgIf, FormsModule, TodoItemComponent, TodoFiltersComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Todos</h1>
    <form (ngSubmit)="add()">
      <!-- ngModel has no signal support yet, so read with draft() and write with set(). -->
      <input
        data-testid="todo-input"
        name="title"
        aria-label="New todo"
        placeholder="What needs doing?"
        autocomplete="off"
        [ngModel]="draft()"
        (ngModelChange)="draft.set($event)"
      />
      <button type="submit">Add</button>
    </form>
    <p *ngIf="error()" role="alert">{{ error() }}</p>

    <div class="toolbar">
      <!-- A self-closing component tag. [filter] in, (filterChange) out: the store owns the value. -->
      <app-todo-filters [filter]="store.filter()" (filterChange)="setFilter($event)" />
    </div>

    <ul class="todo-list">
      <li
        app-todo-item
        *ngFor="let todo of store.visible(); trackBy: trackById"
        [todo]="todo"
        (toggle)="store.toggle($event)"
        (remove)="store.remove($event)"
      ></li>
    </ul>

    <div class="toolbar">
      <span data-testid="todo-remaining">{{ store.remainingLabel() }}</span>
      <button type="button" (click)="store.clearCompleted()" [disabled]="!store.hasCompleted()">Clear completed</button>
    </div>
  `,
})
export class TodosComponent {
  readonly store = inject(TodoStore);
  /** What the user is typing. */
  readonly draft = signal('');
  /** The last validation message, or null. */
  readonly error = signal<string | null>(null);

  /** Adds the draft; on success clears the input and the alert. */
  add(): void {
    const message = this.store.add(this.draft());
    this.error.set(message);
    if (message === null) this.draft.set('');
  }

  /** Forwards the filter buttons to the store. */
  setFilter(filter: TodoFilter): void {
    this.store.setFilter(filter);
  }

  /** trackBy keeps each <li> (and its checkbox focus) when the list changes. */
  trackById(_index: number, todo: { id: number }): number {
    return todo.id;
  }
}
