/**
 * @jest-environment ./tests/helpers/jsdom-with-web-fetch.js
 *
 * Sign-in end to end, minus the browser: the form's fetch is routed to the
 * real route handlers in-process, their Set-Cookie headers fill a cookie
 * jar, and that jar backs the real middleware and the `cookies()` that the
 * dashboard Server Component reads.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { NextRequest } from 'next/server';
import { isRedirectError, getURLFromRedirectError } from 'next/dist/client/components/redirect';
import { POST as loginRoute } from '@/app/api/login/route';
import { POST as logoutRoute } from '@/app/api/logout/route';
import DashboardPage from '@/app/dashboard/page';
import LoginPage from '@/app/login/page';
import { hardNavigate } from '@/auth/navigation';
import { middleware } from '@/middleware';
import { cookieFrom } from '../helpers/api';

/** The browser's cookie jar for localhost. */
let jar: Record<string, string> = {};

jest.mock('@/auth/navigation', () => ({ hardNavigate: jest.fn() }));
jest.mock('next/headers', () => ({
  cookies: () => ({ get: (name: string) => (name in jar ? { name, value: jar[name] } : undefined) }),
}));

/** fetch() that hands each request to the matching route handler. */
async function serverFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const request = new Request(`http://localhost${url}`, init);
  const response = url === '/api/login' ? await loginRoute(request) : url === '/api/logout' ? logoutRoute() : null;
  if (!response) throw new Error(`unexpected fetch ${url}`);
  for (const [name, value] of Object.entries(cookieFrom(response.headers.get('set-cookie') ?? undefined))) {
    if (value) jar[name] = value;
    else delete jar[name];
  }
  return response;
}

/** Runs the dashboard Server Component; returns its output or the redirect target. */
async function visitDashboard() {
  try {
    return { page: await DashboardPage() };
  } catch (error) {
    if (isRedirectError(error)) return { redirectTo: getURLFromRedirectError(error) };
    throw error;
  }
}

async function signIn(email: string, password: string) {
  await userEvent.type(screen.getByLabelText('Email'), email);
  await userEvent.type(screen.getByLabelText('Password'), password);
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

beforeEach(() => {
  jar = {};
  global.fetch = jest.fn(serverFetch) as unknown as typeof fetch;
  jest.mocked(hardNavigate).mockReset();
});

describe('sign-in flow', () => {
  it('the dashboard is protected by middleware and by the Server Component', async () => {
    expect(middleware(new NextRequest('http://localhost/dashboard')).headers.get('location')).toBe('http://localhost/login');
    expect(await visitDashboard()).toEqual({ redirectTo: '/login' });
  });

  it('shows field errors before talking to the server', async () => {
    render(<LoginPage />);
    await signIn('not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password must be at least 8 characters');
    expect(global.fetch).not.toHaveBeenCalled();
  });

  it('rejects wrong credentials without setting a cookie', async () => {
    render(<LoginPage />);
    await signIn('demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    expect(jar).toEqual({});
  });

  it('signs in, renders the dashboard from the cookie, and signs out', async () => {
    const { unmount } = render(<LoginPage />);
    await signIn('  DEMO@example.com ', 'Passw0rd!');
    await waitFor(() => expect(hardNavigate).toHaveBeenCalledWith('/dashboard'));
    expect(jar.tutorial_session).toBeTruthy();
    unmount();

    const withCookie = new NextRequest('http://localhost/dashboard', {
      headers: { cookie: `tutorial_session=${jar.tutorial_session}` },
    });
    expect(middleware(withCookie).headers.get('location')).toBeNull();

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
    await waitFor(() => expect(hardNavigate).toHaveBeenCalledWith('/login'));
    expect(jar).toEqual({});
    expect(await visitDashboard()).toEqual({ redirectTo: '/login' });
  });

  it('a forged cookie gets past middleware but not the Server Component', async () => {
    jar = { tutorial_session: 'eyJlbWFpbCI6ImFAYi5jIn0.forged' };
    expect(middleware(new NextRequest('http://localhost/dashboard', { headers: { cookie: `tutorial_session=${jar.tutorial_session}` } })).headers.get('location')).toBeNull();
    expect(await visitDashboard()).toEqual({ redirectTo: '/login' });
  });
});
