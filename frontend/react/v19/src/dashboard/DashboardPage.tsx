/**
 * Dashboard that reads an orders promise with use under Suspense and an error
 * boundary, shows revenue statistics and signs out.
 *
 * @author Animesh Kumar Dubey
 */
import { Suspense, use, useState } from 'react';
import { useNavigate } from 'react-router';
import { ErrorBoundary } from '../app/ErrorBoundary';
import { useSession, useSessionStore } from '../auth/session';
import { computeStats, type Order } from '../logic/dashboard';
import { formatCents } from '../logic/money';
import { fetchOrders } from './ordersApi';

/** Props exist so unit tests can inject a fake loader; the app loads over HTTP. */
export interface DashboardPageProps {
  loadOrders?: () => Promise<Order[]>;
}

/**
 * The signed-in dashboard. The route's loader (auth/requireAuth.ts) has
 * already turned signed-out visitors away. The orders are read with
 * `use(promise)` under `<Suspense>`, like the catalog.
 */
export function DashboardPage({ loadOrders = fetchOrders }: DashboardPageProps) {
  const user = useSession();
  const store = useSessionStore();
  const navigate = useNavigate();
  const [ordersPromise] = useState(() => loadOrders());

  function signOut() {
    store.signOut();
    navigate('/login', { replace: true });
  }

  if (!user) return null;
  return (
    <>
      <title>Dashboard · React 19 tutorial</title>
      <h1>Dashboard</h1>
      <p data-testid="welcome">Welcome, {user.name}</p>
      <button type="button" onClick={signOut}>
        Sign out
      </button>
      <ErrorBoundary fallback={<p role="alert">Could not load orders</p>}>
        <Suspense fallback={<p>Loading orders…</p>}>
          <Stats ordersPromise={ordersPromise} />
        </Suspense>
      </ErrorBoundary>
    </>
  );
}

/** The statistics; suspends until the orders arrive. */
function Stats({ ordersPromise }: { ordersPromise: Promise<Order[]> }) {
  // Derived during render; the React Compiler (or useMemo) could cache it,
  // but computeStats over a few orders costs less than the bookkeeping.
  const stats = computeStats(use(ordersPromise));
  return (
    <>
      <div className="stats">
        <div>
          Revenue <strong data-testid="stat-revenue">{formatCents(stats.revenueCents)}</strong>
        </div>
        <div>
          Paid orders <strong data-testid="stat-orders">{stats.paidCount}</strong>
        </div>
        <div>
          Average order <strong data-testid="stat-average">{formatCents(stats.averageOrderCents)}</strong>
        </div>
        <div>
          Top category <strong data-testid="stat-top-category">{stats.topCategory ?? 'None'}</strong>
        </div>
      </div>
      <h2>Revenue by category</h2>
      <table>
        <thead>
          <tr>
            <th scope="col">Category</th>
            <th scope="col">Revenue</th>
          </tr>
        </thead>
        <tbody>
          {stats.revenueByCategory.map((row) => (
            <tr key={row.category} data-testid="category-row">
              <td>{row.category}</td>
              <td>{formatCents(row.revenueCents)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}
