/**
 * Unit tests for dashboard.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { SignOutForm } from '@/auth/SignOutForm';
import { signOut } from '@/auth/actions';
import { CategoryTable } from '@/dashboard/CategoryTable';
import { StatCards } from '@/dashboard/StatCards';
import { computeStats } from '@/logic/dashboard';

jest.mock('@/auth/actions', () => ({ signOut: jest.fn(async () => undefined) }));

describe('StatCards', () => {
  it('formats the four numbers', () => {
    const stats = computeStats([
      { id: 1, customer: 'A', category: 'books', totalCents: 1000, status: 'paid', createdAt: '2026-01-01' },
      { id: 2, customer: 'B', category: 'toys', totalCents: 2001, status: 'paid', createdAt: '2026-01-02' },
    ]);
    render(<StatCards stats={stats} />);
    expect(screen.getByTestId('stat-revenue')).toHaveTextContent('$30.01');
    expect(screen.getByTestId('stat-orders')).toHaveTextContent('2');
    expect(screen.getByTestId('stat-average')).toHaveTextContent('$15.00');
    expect(screen.getByTestId('stat-top-category')).toHaveTextContent('toys');
  });

  it('shows None when nothing is paid', () => {
    render(<StatCards stats={computeStats([])} />);
    expect(screen.getByTestId('stat-top-category')).toHaveTextContent('None');
    expect(screen.getByTestId('stat-average')).toHaveTextContent('$0.00');
  });
});

describe('CategoryTable', () => {
  it('renders one row per category with formatted revenue', () => {
    render(
      <CategoryTable
        rows={[
          { category: 'electronics', revenueCents: 60995 },
          { category: 'books', revenueCents: 1999 },
        ]}
      />,
    );
    const rows = screen.getAllByTestId('category-row');
    expect(rows).toHaveLength(2);
    expect(rows[0]).toHaveTextContent('electronics$609.95');
  });
});

describe('SignOutForm', () => {
  it('is a form whose action is the signOut Server Action', async () => {
    render(<SignOutForm />);
    await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    await waitFor(() => expect(signOut).toHaveBeenCalled());
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign out' })).toBeEnabled());
  });
});
