/**
 * Presentational table component listing revenue per category, receiving its
 * rows through a required input.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor } from '@angular/common';
import { ChangeDetectionStrategy, Component, Input } from '@angular/core';

import { CategoryRevenue } from '../core/logic/dashboard';
import { MoneyPipe } from '../shared/money.pipe';

/** Revenue per category, one row each, highest first (the order computeStats gives). */
@Component({
  selector: 'app-category-table',
  standalone: true,
  imports: [NgFor, MoneyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <table>
      <caption>Revenue by category</caption>
      <thead><tr><th scope="col">Category</th><th scope="col">Revenue</th></tr></thead>
      <tbody>
        <tr data-testid="category-row" *ngFor="let row of rows">
          <td>{{ row.category }}</td>
          <td>{{ row.revenueCents | money }}</td>
        </tr>
      </tbody>
    </table>
  `,
})
export class CategoryTableComponent {
  /** The rows to show. */
  @Input({ required: true }) rows!: CategoryRevenue[];
}
