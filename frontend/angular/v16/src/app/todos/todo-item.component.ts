/**
 * Todo list row component on an li attribute selector, with a required todo
 * input and toggle and remove outputs.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output } from '@angular/core';

import { Todo } from '../core/logic/todos';

/**
 * One row of the list. The selector is an attribute on `<li>` so the list
 * stays `<ul><li>` (an element selector would put `<app-todo-item>` between
 * them).
 *
 * `@Input({ required: true })` (new in 16) makes the compiler reject a
 * template that forgets `[todo]`, so the `!` below is now backed by a check.
 */
@Component({
  selector: 'li[app-todo-item]',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    'data-testid': 'todo-item',
    '[class.done]': 'todo.done',
  },
  template: `
    <input type="checkbox" [checked]="todo.done" (change)="toggle.emit(todo.id)" [attr.aria-label]="'Toggle ' + todo.title" />
    <span data-testid="todo-title">{{ todo.title }}</span>
    <button type="button" (click)="remove.emit(todo.id)">Delete {{ todo.title }}</button>
  `,
})
export class TodoItemComponent {
  /** The todo to show. Required: leaving it out is a compile error. */
  @Input({ required: true }) todo!: Todo;
  /** Emits the todo's id when the checkbox changes. */
  @Output() readonly toggle = new EventEmitter<number>();
  /** Emits the todo's id when Delete is pressed. */
  @Output() readonly remove = new EventEmitter<number>();
}
