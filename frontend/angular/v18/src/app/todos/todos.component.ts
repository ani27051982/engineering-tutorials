/**
 * Todos page component driven by signals and control flow, showing the notice
 * component's default content when the list is empty.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { NoticeComponent } from '../shared/notice.component';
import { TodoFiltersComponent } from './todo-filters.component';
import { TodoItemComponent } from './todo-item.component';
import { TodoStore } from './todo-store';

/**
 * The todo page. It owns only the form (the draft title and its error); the
 * list lives in TodoStore.
 *
 * Runs without zone.js: the draft, the error and the store are signals, so
 * Angular knows exactly when this view must be checked again.
 */
@Component({
  selector: 'app-todos',
  standalone: true,
  imports: [FormsModule, NoticeComponent, TodoItemComponent, TodoFiltersComponent],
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
        <!-- No projected content, so the notice shows its <ng-content> default. -->
        <li><app-notice /></li>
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
