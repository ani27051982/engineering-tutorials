/**
 * Presentational table listing revenue per category from a required signal
 * input, loaded by the dashboard through @defer.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, input } from '@angular/core';

import { CategoryRevenue } from '../core/logic/dashboard';
import { MoneyPipe } from '../shared/money.pipe';

/**
 * Revenue per category, one row each, highest first (the order computeStats
 * gives). The dashboard loads this component with @defer, so its code ships
 * in a separate chunk.
 */
@Component({
  selector: 'app-category-table',
  standalone: true,
  imports: [MoneyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <table>
      <caption>Revenue by category</caption>
      <thead><tr><th scope="col">Category</th><th scope="col">Revenue</th></tr></thead>
      <tbody>
        @for (row of rows(); track row.category) {
          <tr data-testid="category-row">
            <td>{{ row.category }}</td>
            <td>{{ row.revenueCents | money }}</td>
          </tr>
        }
      </tbody>
    </table>
  `,
})
export class CategoryTableComponent {
  /** The rows to show. */
  readonly rows = input.required<CategoryRevenue[]>();
}
