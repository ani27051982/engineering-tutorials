/**
 * Sign-in end to end, minus the browser: the form's fetch is routed to the
 * real API route handlers in-process, the Set-Cookie they return plays the
 * browser's cookie jar, and that cookie is fed to the real middleware and the
 * dashboard's getServerSideProps.
 *
 * @author Animesh Kumar Dubey
 */
import 'next/dist/server/node-polyfill-fetch';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { GetServerSidePropsContext } from 'next';
import { NextRequest } from 'next/server';
import { hardNavigate } from '@/auth/navigation';
import { middleware } from '@/middleware';
import DashboardPage, { getServerSideProps } from '@/pages/dashboard';
import LoginPage from '@/pages/login';
import loginHandler from '@/pages/api/login';
import logoutHandler from '@/pages/api/logout';
import { callApi, cookieFrom, fakeResponse } from '../helpers/api';

jest.mock('@/auth/navigation', () => ({ hardNavigate: jest.fn() }));

/** The browser's cookie jar for localhost. */
let jar: Record<string, string> = {};

/** fetch() that hands each request to the matching API route. */
async function serverFetch(url: string, init: RequestInit = {}) {
  const handler = url === '/api/login' ? loginHandler : url === '/api/logout' ? logoutHandler : null;
  if (!handler) throw new Error(`unexpected fetch ${url}`);
  const result = await callApi(handler, {
    method: init.method,
    body: init.body ? JSON.parse(String(init.body)) : undefined,
    cookies: jar,
  });
  const cookie = cookieFrom(result.headers['set-cookie']);
  for (const [name, value] of Object.entries(cookie)) {
    if (value) jar[name] = value;
    else delete jar[name];
  }
  return fakeResponse(result.status, result.body);
}

async function dashboardProps() {
  const res = { setHeader: jest.fn() };
  const context = { req: { cookies: { ...jar } }, res } as unknown as GetServerSidePropsContext;
  return { result: await getServerSideProps(context), res };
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
  it('the dashboard is protected by middleware and by getServerSideProps', async () => {
    const response = middleware(new NextRequest('http://localhost/dashboard'));
    expect(response.headers.get('location')).toBe('http://localhost/login');
    expect((await dashboardProps()).result).toEqual({ redirect: { destination: '/login', permanent: false } });
  });

  it('shows field errors before talking to the server', async () => {
    render(<LoginPage />);
    await signIn('not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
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

    // The browser now requests /dashboard with the cookie: middleware passes it on...
    const cookieHeader = `tutorial_session=${jar.tutorial_session}`;
    expect(middleware(new NextRequest('http://localhost/dashboard', { headers: { cookie: cookieHeader } })).headers.get('location')).toBeNull();
    // ...and getServerSideProps verifies it and computes the stats.
    const { result } = await dashboardProps();
    if (!('props' in result)) throw new Error('expected props');
    render(<DashboardPage {...(await result.props)} />);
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
    expect((await dashboardProps()).result).toEqual({ redirect: { destination: '/login', permanent: false } });
  });

  it('a forged cookie gets past middleware but not getServerSideProps, which also clears it', async () => {
    jar = { tutorial_session: 'eyJlbWFpbCI6ImFAYi5jIn0.forged' };
    const { result, res } = await dashboardProps();
    expect(result).toEqual({ redirect: { destination: '/login', permanent: false } });
    expect(res.setHeader).toHaveBeenCalledWith('Set-Cookie', expect.stringContaining('Max-Age=0'));
  });
});
