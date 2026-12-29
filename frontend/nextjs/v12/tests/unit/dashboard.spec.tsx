/**
 * Unit tests for dashboard.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { SignOutButton } from '@/auth/SignOutButton';
import { hardNavigate } from '@/auth/navigation';
import { CategoryTable } from '@/dashboard/CategoryTable';
import { StatCards } from '@/dashboard/StatCards';
import { computeStats } from '@/logic/dashboard';
import { fakeResponse } from '../helpers/api';

jest.mock('@/auth/navigation', () => ({ hardNavigate: jest.fn() }));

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

describe('SignOutButton', () => {
  it('POSTs to /api/logout and then leaves for /login', async () => {
    const fetchMock = jest.fn().mockResolvedValue(fakeResponse(204));
    global.fetch = fetchMock as unknown as typeof fetch;
    render(<SignOutButton />);
    await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(fetchMock).toHaveBeenCalledWith('/api/logout', { method: 'POST' });
    await waitFor(() => expect(hardNavigate).toHaveBeenCalledWith('/login'));
  });

  it.each([
    ['the server answers with an error', () => Promise.resolve(fakeResponse(500))],
    ['the network is down', () => Promise.reject(new Error('offline'))],
  ])('stays and says so when %s: the visitor is still signed in', async (_name, answer) => {
    jest.mocked(hardNavigate).mockReset();
    global.fetch = jest.fn(answer) as unknown as typeof fetch;
    render(<SignOutButton />);
    await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not sign out. Try again.');
    expect(screen.getByRole('button', { name: 'Sign out' })).toBeEnabled();
    expect(hardNavigate).not.toHaveBeenCalled();
  });
});
