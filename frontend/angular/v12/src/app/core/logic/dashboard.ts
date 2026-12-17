/**
 * Dashboard statistics over a list of orders.
 *
 * Generated from frontend/shared/logic: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */

export type OrderStatus = 'paid' | 'refunded' | 'pending';

export interface Order {
  id: number;
  customer: string;
  category: string;
  totalCents: number;
  status: OrderStatus;
  /** ISO date, YYYY-MM-DD. */
  createdAt: string;
}

export interface CategoryRevenue {
  category: string;
  revenueCents: number;
}

export interface DashboardStats {
  revenueCents: number;
  paidCount: number;
  averageOrderCents: number;
  refundedCount: number;
  pendingCount: number;
  topCategory: string | null;
  revenueByCategory: CategoryRevenue[];
}

/** Only paid orders count as revenue; the average rounds down. */
export function computeStats(orders: Order[]): DashboardStats {
  const paid = orders.filter((o) => o.status === 'paid');
  const revenueCents = paid.reduce((sum, o) => sum + o.totalCents, 0);
  const byCategory = new Map<string, number>();
  for (const o of paid) byCategory.set(o.category, (byCategory.get(o.category) || 0) + o.totalCents);
  const revenueByCategory = Array.from(byCategory, ([category, revenue]) => ({ category, revenueCents: revenue })).sort(
    (a, b) => b.revenueCents - a.revenueCents || (a.category < b.category ? -1 : a.category > b.category ? 1 : 0),
  );
  return {
    revenueCents,
    paidCount: paid.length,
    averageOrderCents: paid.length ? Math.floor(revenueCents / paid.length) : 0,
    refundedCount: orders.filter((o) => o.status === 'refunded').length,
    pendingCount: orders.filter((o) => o.status === 'pending').length,
    topCategory: revenueByCategory.length ? revenueByCategory[0].category : null,
    revenueByCategory,
  };
}
