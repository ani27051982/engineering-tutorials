/**
 * Dashboard that reads the user from the session store, loads orders with an
 * abortable effect and shows revenue statistics.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useSession } from '../auth/useSession';
import { sessionStore as defaultSessionStore, type SessionStore } from '../auth/sessionStore';
import { computeStats, type Order } from '../logic/dashboard';
import { formatCents } from '../logic/money';
import { fetchOrders } from './ordersApi';

type OrdersState = { status: 'loading' } | { status: 'error' } | { status: 'ready'; orders: Order[] };

/** Props exist so unit tests can inject fakes; the app uses the defaults. */
export interface DashboardPageProps {
  loadOrders?: (signal: AbortSignal) => Promise<Order[]>;
  sessionStore?: SessionStore;
}

/**
 * The signed-in dashboard. The route's loader (auth/requireAuth.ts) has
 * already turned signed-out visitors away, so this component can assume a
 * user, except for the moment right after "Sign out".
 */
export function DashboardPage({ loadOrders = fetchOrders, sessionStore = defaultSessionStore }: DashboardPageProps) {
  const user = useSession(sessionStore);
  const navigate = useNavigate();
  const [state, setState] = useState<OrdersState>({ status: 'loading' });

  useEffect(() => {
    const controller = new AbortController();
    loadOrders(controller.signal).then(
      (orders) => setState({ status: 'ready', orders }),
      () => {
        if (!controller.signal.aborted) setState({ status: 'error' });
      },
    );
    return () => controller.abort();
  }, [loadOrders]);

  // Derived data is computed, not stored: no state to keep in sync.
  const stats = useMemo(() => (state.status === 'ready' ? computeStats(state.orders) : null), [state]);

  function signOut() {
    sessionStore.signOut();
    navigate('/login', { replace: true });
  }

  if (!user) return null;
  return (
    <>
      <h1>Dashboard</h1>
      <p data-testid="welcome">Welcome, {user.name}</p>
      <button type="button" onClick={signOut}>
        Sign out
      </button>
      {state.status === 'loading' && <p>Loading orders…</p>}
      {state.status === 'error' && <p role="alert">Could not load orders</p>}
      {stats && (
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
      )}
    </>
  );
}
