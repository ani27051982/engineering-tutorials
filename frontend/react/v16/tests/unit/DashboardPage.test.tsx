/**
 * Unit tests for DashboardPage.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen } from '@testing-library/react';
import { Route, Switch } from 'react-router-dom';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';
import { DashboardPage } from '../../src/dashboard/DashboardPage';
import type { Order } from '../../src/logic/dashboard';
import { apiData } from '../helpers/mockFetch';

const orders = apiData<Order[]>('orders');

function setup(loadOrders: () => Promise<Order[]>) {
  sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
  return renderWithRouter(
    <Switch>
      <Route path="/dashboard">
        <DashboardPage loadOrders={loadOrders} />
      </Route>
      <Route path="/login">
        <p>login here</p>
      </Route>
    </Switch>,
    '/dashboard',
  );
}

describe('DashboardPage', () => {
  it('welcomes the user and shows the order statistics', async () => {
    setup(() => Promise.resolve(orders));
    expect(screen.getByTestId('welcome')).toHaveTextContent('Welcome, Demo User');
    expect(await screen.findByTestId('stat-revenue')).toHaveTextContent('$1,080.82');
    expect(screen.getByTestId('stat-orders')).toHaveTextContent('12');
    expect(screen.getByTestId('stat-average')).toHaveTextContent('$90.06');
    expect(screen.getByTestId('stat-top-category')).toHaveTextContent('electronics');
  });

  it('lists revenue per category, highest first', async () => {
    setup(() => Promise.resolve(orders));
    const rows = await screen.findAllByTestId('category-row');
    expect(rows.map((r) => r.textContent)).toEqual(['electronics$609.95', 'books$195.95', 'kitchen$169.96', 'toys$104.96']);
  });

  it('shows None as the top category when nothing is paid', async () => {
    setup(() => Promise.resolve(orders.map((o) => ({ ...o, status: 'pending' as const }))));
    expect(await screen.findByTestId('stat-top-category')).toHaveTextContent('None');
    expect(screen.queryAllByTestId('category-row')).toHaveLength(0);
  });

  it('shows an alert when the orders cannot be loaded', async () => {
    setup(() => Promise.reject(new Error('offline')));
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load orders');
  });

  it('signs out and goes to /login', async () => {
    const { user } = setup(() => Promise.resolve(orders));
    await user.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByText('login here')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
  });
});
