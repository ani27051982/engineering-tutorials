/**
 * Table showing revenue per category, highest first, with formatted amounts.
 *
 * @author Animesh Kumar Dubey
 */
import type { CategoryRevenue } from '@/logic/dashboard';
import { formatCents } from '@/logic/money';

/** Revenue per category, highest first (the order computeStats returns). */
export function CategoryTable({ rows }: { rows: CategoryRevenue[] }) {
  return (
    <table>
      <caption>Revenue by category</caption>
      <thead>
        <tr>
          <th scope="col">Category</th>
          <th scope="col">Revenue</th>
        </tr>
      </thead>
      <tbody>
        {rows.map((row) => (
          <tr key={row.category} data-testid="category-row">
            <td>{row.category}</td>
            <td>{formatCents(row.revenueCents)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
