/**
 * Unit tests for LoginPage.
 *
 * @author Animesh Kumar Dubey
 */
import { screen, waitFor } from '@testing-library/react';
import { renderRoutes } from '../helpers/renderApp';
import { createAuthService, type AuthService } from '../../src/auth/authService';
import { LoginPage } from '../../src/auth/LoginPage';
import { createSessionStore } from '../../src/auth/sessionStore';

async function setup(authService: AuthService = createAuthService(undefined, 0)) {
  const sessionStore = createSessionStore(sessionStorage);
  const { router, user } = await renderRoutes(
    [
      { path: '/login', element: <LoginPage authService={authService} /> },
      { path: '/dashboard', element: <p>dashboard here</p> },
    ],
    '/login',
    sessionStore,
  );
  return { user, router, sessionStore };
}

async function fill(user: Awaited<ReturnType<typeof setup>>['user'], email: string, password: string) {
  if (email) await user.type(screen.getByLabelText('Email'), email);
  if (password) await user.type(screen.getByLabelText('Password'), password);
  await user.click(screen.getByRole('button', { name: 'Sign in' }));
}

describe('LoginPage', () => {
  it('labels the inputs (ids from useId) and sets the page title', async () => {
    await setup();
    const email = screen.getByLabelText('Email');
    expect(email).toHaveAttribute('type', 'email');
    expect(email.id).toMatch(/-email$/);
    expect(document.title).toBe('Sign in · React 19 tutorial');
    expect(screen.getByLabelText('Password')).toHaveAttribute('type', 'password');
    expect(email.closest('form')).toHaveAttribute('novalidate');
  });

  it('shows both field errors and never calls the service', async () => {
    const signIn = vi.fn();
    const { user } = await setup({ signIn });
    await fill(user, 'not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password must be at least 8 characters');
    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true');
    // ref passed as a prop to TextField: focus moves to the first invalid field.
    // The move happens in a useEffect, which can run just after the errors are
    // painted, so wait for it rather than checking in the same tick.
    await waitFor(() => expect(screen.getByLabelText('Email')).toHaveFocus());
    expect(signIn).not.toHaveBeenCalled();
  });

  it('shows "required" errors for an empty form', async () => {
    const { user } = await setup();
    await fill(user, '', '');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Email is required');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password is required');
  });

  it('shows an alert for wrong credentials and stays on the page', async () => {
    const { user, router } = await setup();
    await fill(user, 'demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    expect(screen.queryByTestId('email-error')).not.toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/login');
    // React reset the form after the action; defaultValue brought the email back.
    expect(screen.getByLabelText('Email')).toHaveValue('demo@example.com');
    expect(screen.getByLabelText('Password')).toHaveValue('');
  });

  it('useFormStatus disables the button while the action is pending', async () => {
    let resolve!: (value: null) => void;
    const { user } = await setup({ signIn: () => new Promise((r) => (resolve = r)) });
    await fill(user, 'demo@example.com', 'Passw0rd!');
    expect(await screen.findByText('Checking…')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled();
    resolve(null);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeEnabled();
  });

  it('says so when the request itself fails, and lets the visitor try again', async () => {
    const { user } = await setup({ signIn: () => Promise.reject(new Error('offline')) });
    await fill(user, 'demo@example.com', 'Passw0rd!');
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not sign in. Try again.');
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeEnabled();
  });

  it('stores the user and goes to /dashboard on success', async () => {
    const { user, router, sessionStore } = await setup();
    await fill(user, '  DEMO@example.com ', 'Passw0rd!');
    expect(await screen.findByText('dashboard here')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/dashboard');
    expect(sessionStore.getSnapshot()).toEqual({ email: 'demo@example.com', name: 'Demo User' });
  });
});
