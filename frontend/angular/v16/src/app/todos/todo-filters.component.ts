/**
 * Filter button bar for All, Active and Completed todos, using an input and
 * output pair for two-way binding.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor } from '@angular/common';
import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output } from '@angular/core';

import { TodoFilter } from '../core/logic/todos';

/** The three filter buttons, in display order. */
export const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

/**
 * The All / Active / Completed buttons. `filter` plus `filterChange` is the
 * classic two-way binding pair, so a parent can write `[(filter)]="..."`.
 * (Angular 17.2 replaces the pair with a single `model()`.)
 */
@Component({
  selector: 'app-todo-filters',
  standalone: true,
  imports: [NgFor],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <button
      *ngFor="let f of filters"
      type="button"
      [attr.aria-pressed]="f.value === filter"
      (click)="filterChange.emit(f.value)"
    >{{ f.label }}</button>
  `,
})
export class TodoFiltersComponent {
  readonly filters = FILTERS;
  /** The selected filter. */
  @Input({ required: true }) filter!: TodoFilter;
  /** Emits the filter the user picked. */
  @Output() readonly filterChange = new EventEmitter<TodoFilter>();
}
