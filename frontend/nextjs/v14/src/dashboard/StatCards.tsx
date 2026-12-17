/**
 * Description list showing the dashboard's revenue, paid order count, average
 * order value and top category.
 *
 * @author Animesh Kumar Dubey
 */
import type { DashboardStats } from '@/logic/dashboard';
import { formatCents } from '@/logic/money';

/** The four headline numbers as a description list. */
export function StatCards({ stats }: { stats: DashboardStats }) {
  return (
    <dl className="stats">
      <div>
        <dt>Revenue</dt>
        <dd data-testid="stat-revenue">{formatCents(stats.revenueCents)}</dd>
      </div>
      <div>
        <dt>Paid orders</dt>
        <dd data-testid="stat-orders">{stats.paidCount}</dd>
      </div>
      <div>
        <dt>Average order</dt>
        <dd data-testid="stat-average">{formatCents(stats.averageOrderCents)}</dd>
      </div>
      <div>
        <dt>Top category</dt>
        <dd data-testid="stat-top-category">{stats.topCategory ?? 'None'}</dd>
      </div>
    </dl>
  );
}
