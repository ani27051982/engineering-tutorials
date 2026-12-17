/**
 * Sign-in end to end, minus the browser: the real login page and form, the
 * real Server Actions (signIn, signOut) with the async cookies() resolving to
 * a cookie jar, the real middleware, and the real dashboard Server Component.
 * followRedirects() stands in for the client router following an action's
 * redirect().
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { NextRequest } from 'next/server';
import { getURLFromRedirectError } from 'next/dist/client/components/redirect';
import { isRedirectError } from 'next/dist/client/components/redirect-error';
import DashboardPage from '@/app/dashboard/page';
import LoginPage from '@/app/login/page';
import { middleware } from '@/middleware';
import { createCookieJar } from '../helpers/cookie-jar';
import { navigations } from '../helpers/server-actions';

const jar = createCookieJar();
jest.mock('next/headers', () => ({ cookies: async () => jar }));
// after() needs a live request; in the test it runs the task straight away.
jest.mock('next/server', () => ({ ...jest.requireActual('next/server'), after: (task: () => void) => task() }));
jest.mock('@/auth/actions', () => {
  const actual = jest.requireActual('@/auth/actions');
  const { followRedirects } = jest.requireActual('../helpers/server-actions');
  return { ...actual, signIn: followRedirects(actual.signIn), signOut: followRedirects(actual.signOut) };
});

/** Runs the dashboard Server Component; returns its output or the redirect target. */
async function visitDashboard() {
  try {
    return { page: await DashboardPage() };
  } catch (error) {
    if (isRedirectError(error)) return { redirectTo: getURLFromRedirectError(error) };
    throw error;
  }
}

function dashboardRequest() {
  const cookie = jar.values.tutorial_session;
  return new NextRequest('http://localhost/dashboard', { headers: cookie ? { cookie: `tutorial_session=${cookie}` } : {} });
}

async function signIn(email: string, password: string) {
  await userEvent.type(screen.getByLabelText('Email'), email);
  await userEvent.type(screen.getByLabelText('Password'), password);
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

beforeEach(() => {
  jar.values = {};
  navigations.length = 0;
});

describe('sign-in flow with Server Actions', () => {
  it('the dashboard is protected by middleware and by the Server Component', async () => {
    expect(middleware(dashboardRequest()).headers.get('location')).toBe('http://localhost/login');
    expect(await visitDashboard()).toEqual({ redirectTo: '/login' });
  });

  it('shows field errors before talking to the server', async () => {
    render(<LoginPage />);
    await signIn('not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password must be at least 8 characters');
    expect(jar.values).toEqual({});
    expect(navigations).toEqual([]);
  });

  it('rejects wrong credentials through the action state', async () => {
    render(<LoginPage />);
    await signIn('demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    expect(jar.values).toEqual({});
  });

  it('signs in, renders the dashboard from the cookie, and signs out', async () => {
    const { unmount } = render(<LoginPage />);
    await signIn('  DEMO@example.com ', 'Passw0rd!');
    await waitFor(() => expect(navigations).toEqual(['/dashboard']));
    expect(jar.values.tutorial_session).toBeTruthy();
    unmount();

    expect(middleware(dashboardRequest()).headers.get('location')).toBeNull();
    const { page } = await visitDashboard();
    render(page!);
    expect(screen.getByTestId('welcome')).toHaveTextContent('Welcome, Demo User');
    expect(screen.getByTestId('stat-revenue')).toHaveTextContent('$1,080.82');
    expect(screen.getByTestId('stat-orders')).toHaveTextContent('12');
    expect(screen.getByTestId('stat-average')).toHaveTextContent('$90.06');
    expect(screen.getByTestId('stat-top-category')).toHaveTextContent('electronics');
    const rows = screen.getAllByTestId('category-row');
    expect(rows).toHaveLength(4);
    expect(rows[0]).toHaveTextContent('electronics');
    expect(rows[0]).toHaveTextContent('$609.95');

    await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    await waitFor(() => expect(navigations).toEqual(['/dashboard', '/login']));
    expect(jar.values).toEqual({});
    expect(await visitDashboard()).toEqual({ redirectTo: '/login' });
  });

  it('a forged cookie gets past middleware but not the Server Component', async () => {
    jar.values.tutorial_session = 'eyJlbWFpbCI6ImFAYi5jIn0.forged';
    expect(middleware(dashboardRequest()).headers.get('location')).toBeNull();
    expect(await visitDashboard()).toEqual({ redirectTo: '/login' });
  });
});
