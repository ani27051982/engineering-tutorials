/**
 * Todos page using @for control flow, ngModel bound straight to a signal, and
 * two-way filter binding into the store.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { TodoFiltersComponent } from './todo-filters.component';
import { TodoItemComponent } from './todo-item.component';
import { TodoStore } from './todo-store';

/**
 * The todo page. It owns only the form (the draft title and its error); the
 * list lives in TodoStore.
 *
 * Angular 17's built-in control flow replaces *ngIf and *ngFor: `@for`
 * requires a `track` expression (no more forgotten trackBy), and nothing
 * needs to be imported from @angular/common.
 */
@Component({
  selector: 'app-todos',
  standalone: true,
  imports: [FormsModule, TodoItemComponent, TodoFiltersComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Todos</h1>
    <form (ngSubmit)="add()">
      <!-- Two-way binding straight into a signal (17.2): no draft() / draft.set() pair. -->
      <input
        data-testid="todo-input"
        name="title"
        aria-label="New todo"
        placeholder="What needs doing?"
        autocomplete="off"
        [(ngModel)]="draft"
      />
      <button type="submit">Add</button>
    </form>
    @if (error(); as message) {
      <p role="alert">{{ message }}</p>
    }

    <div class="toolbar">
      <app-todo-filters [(filter)]="store.filter" />
    </div>

    <ul class="todo-list">
      @for (todo of store.visible(); track todo.id) {
        <li app-todo-item [todo]="todo" (toggle)="store.toggle($event)" (remove)="store.remove($event)"></li>
      } @empty {
        <li class="muted">Nothing to show.</li>
      }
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
}
