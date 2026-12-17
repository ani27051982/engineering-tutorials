/**
 * Filter button bar for All, Active and Completed todos that shares the
 * selected filter two-way through model().
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, model } from '@angular/core';

import { TodoFilter } from '../core/logic/todos';

/** The three filter buttons, in display order. */
export const FILTERS: { value: TodoFilter; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'active', label: 'Active' },
  { value: 'completed', label: 'Completed' },
];

/**
 * The All / Active / Completed buttons.
 *
 * `model()` (developer preview in 17.2) is a writable signal input: calling
 * `filter.set()` here updates the parent's bound signal through
 * `[(filter)]="..."`. In v16 this took an @Input plus an @Output named
 * `filterChange`.
 */
@Component({
  selector: 'app-todo-filters',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @for (f of filters; track f.value) {
      <button type="button" [attr.aria-pressed]="f.value === filter()" (click)="filter.set(f.value)">{{ f.label }}</button>
    }
  `,
})
export class TodoFiltersComponent {
  readonly filters = FILTERS;
  /** The selected filter, shared two-way with the parent. */
  readonly filter = model.required<TodoFilter>();
}
