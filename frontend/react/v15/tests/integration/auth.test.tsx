/**
 * Integration tests for auth.
 *
 * @author Animesh Kumar Dubey
 */
import { screen } from '@testing-library/dom';
import { cleanup } from '../helpers/render';
import { SESSION_KEY } from '../../src/auth/session';
import { mockFetch } from '../helpers/mockFetch';
import { renderApp } from '../helpers/renderApp';

async function signIn(user: ReturnType<typeof renderApp>['user'], email: string, password: string) {
  await user.type(screen.getByLabelText('Email'), email);
  await user.type(screen.getByLabelText('Password'), password);
  await user.click(screen.getByRole('button', { name: 'Sign in' }));
}

describe('auth journey: guard, sign in, dashboard, sign out', () => {
  beforeEach(() => {
    mockFetch();
  });
  afterEach(() => vi.unstubAllGlobals());

  it('redirects a signed-out visitor from /dashboard to /login', async () => {
    renderApp('/dashboard');
    expect(await screen.findByRole('heading', { level: 1, name: 'Sign in' })).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
  });

  it('shows field errors before talking to the server', async () => {
    const { user } = renderApp('/login');
    await signIn(user, 'not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
  });

  it('rejects wrong credentials', async () => {
    const { user } = renderApp('/login');
    await signIn(user, 'demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
  });

  it('signs in, shows stats, survives a reload and signs out', async () => {
    const first = renderApp('/login');
    await signIn(first.user, '  DEMO@example.com ', 'Passw0rd!');
    expect(await screen.findByTestId('welcome')).toHaveTextContent('Welcome, Demo User');
    expect(screen.getByTestId('location')).toHaveTextContent('/dashboard');
    expect(await screen.findByTestId('stat-revenue')).toHaveTextContent('$1,080.82');
    expect(screen.getAllByTestId('category-row')).toHaveLength(4);
    expect(screen.getByText('Signed in as Demo User')).toBeInTheDocument();
    expect(sessionStorage.getItem(SESSION_KEY)).toContain('Demo User');

    // "Reload": throw the whole tree away and mount a fresh app at /dashboard.
    cleanup();
    const second = renderApp('/dashboard');
    expect(await screen.findByTestId('welcome')).toHaveTextContent('Welcome, Demo User');

    await second.user.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Sign in' })).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();

    // The nav link to the dashboard now bounces back to the sign-in page.
    await second.user.click(screen.getByRole('link', { name: 'Dashboard' }));
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
    expect(screen.queryByTestId('welcome')).not.toBeInTheDocument();
  });
});
