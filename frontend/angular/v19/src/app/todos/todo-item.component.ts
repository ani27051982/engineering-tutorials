/**
 * Todo list row component on an li attribute selector, with a required signal
 * input and toggle and remove output() events.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { Todo } from '../core/logic/todos';

/**
 * One row of the list, on an `<li>` (attribute selector) so the list stays
 * `<ul><li>`.
 *
 * Signal inputs and the output() function (added in 17.1 and 17.3, stable
 * since 19.0): `todo` is a read-only signal, required at compile time, and
 * the outputs need no EventEmitter. No `standalone: true`: it is the default
 * in 19.
 */
@Component({
  selector: 'li[app-todo-item]',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    'data-testid': 'todo-item',
    '[class.done]': 'todo().done',
  },
  template: `
    <input type="checkbox" [checked]="todo().done" (change)="toggle.emit(todo().id)" [attr.aria-label]="'Toggle ' + todo().title" />
    <span data-testid="todo-title">{{ todo().title }}</span>
    <button type="button" (click)="remove.emit(todo().id)">Delete {{ todo().title }}</button>
  `,
})
export class TodoItemComponent {
  /** The todo to show; leaving `[todo]` out is a compile error. */
  readonly todo = input.required<Todo>();
  /** Emits the todo's id when the checkbox changes. */
  readonly toggle = output<number>();
  /** Emits the todo's id when Delete is pressed. */
  readonly remove = output<number>();
}
