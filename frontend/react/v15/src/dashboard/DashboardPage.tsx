/**
 * React 15 class dashboard that loads orders in componentDidMount, shows
 * derived revenue statistics and a category table, and signs out.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import type { RouteComponentProps } from 'react-router-dom';
import { sessionStoreShape, withSession, type SessionProps } from '../auth/session';
import { computeStats, type Order } from '../logic/dashboard';
import { formatCents } from '../logic/money';
import { fetchOrders } from './ordersApi';

/** Props: the router's (history), the session's, and an injectable loader. */
export interface DashboardPageProps extends RouteComponentProps<{}>, SessionProps {
  /** Optional: `defaultProps` supplies the real one. */
  loadOrders?: () => Promise<Order[]>;
}

type DashboardState = { status: 'loading' } | { status: 'error' } | { status: 'ready'; orders: Order[] };

/**
 * The signed-in dashboard. `<PrivateRoute>` (auth/PrivateRoute.tsx) has
 * already turned signed-out visitors away.
 *
 * Data loading, React 15 style: start the request in `componentDidMount`
 * (never in `render` or the constructor), and keep a `mounted` flag so a
 * response that arrives after the page is gone does not call `setState`.
 */
export class DashboardPageView extends Component<DashboardPageProps, DashboardState> {
  static propTypes = {
    loadOrders: PropTypes.func.isRequired,
    session: sessionStoreShape.isRequired,
    user: PropTypes.shape({ name: PropTypes.string.isRequired }),
    history: PropTypes.shape({ replace: PropTypes.func.isRequired }).isRequired,
  };

  static defaultProps = { loadOrders: fetchOrders };

  state: DashboardState = { status: 'loading' };
  private mounted = false;

  componentDidMount() {
    this.mounted = true;
    // `!`: TypeScript's React 15 types do not know about defaultProps.
    this.props.loadOrders!().then(
      (orders) => {
        if (this.mounted) this.setState(() => ({ status: 'ready', orders }));
      },
      () => {
        if (this.mounted) this.setState(() => ({ status: 'error' }));
      },
    );
  }

  componentWillUnmount() {
    this.mounted = false;
  }

  signOut = () => {
    this.props.session.signOut();
    this.props.history.replace('/login');
  };

  render() {
    const { user } = this.props;
    if (!user) return null; // the moment right after "Sign out"
    const state = this.state;
    // Derived data is computed in render, not stored: nothing to keep in sync.
    const stats = state.status === 'ready' ? computeStats(state.orders) : null;
    return (
      <div>
        <h1>Dashboard</h1>
        <p data-testid="welcome">Welcome, {user.name}</p>
        <button type="button" onClick={this.signOut}>
          Sign out
        </button>
        {state.status === 'loading' && <p>Loading orders…</p>}
        {state.status === 'error' && <p role="alert">Could not load orders</p>}
        {stats && (
          // No fragments in React 15: a component returns exactly one element.
          <div>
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
                Top category <strong data-testid="stat-top-category">{stats.topCategory || 'None'}</strong>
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
          </div>
        )}
      </div>
    );
  }
}

/** The page as the router mounts it: the view connected to the session. */
export const DashboardPage = withSession(DashboardPageView);
