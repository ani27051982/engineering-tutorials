/**
 * Unit tests for LoginPage.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen } from '@testing-library/dom';
import { Route, Switch } from 'react-router-dom';
import { createAuthService, type AuthService } from '../../src/auth/authService';
import { LoginPage } from '../../src/auth/LoginPage';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';

function setup(authService: AuthService = createAuthService(undefined, 0)) {
  return renderWithRouter(
    <Switch>
      <Route path="/login" render={(routeProps) => <LoginPage {...routeProps} authService={authService} />} />
      <Route path="/dashboard" render={() => <p>dashboard here</p>} />
    </Switch>,
    '/login',
  );
}

async function fill(user: ReturnType<typeof setup>['user'], email: string, password: string) {
  if (email) await user.type(screen.getByLabelText('Email'), email);
  if (password) await user.type(screen.getByLabelText('Password'), password);
  await user.click(screen.getByRole('button', { name: 'Sign in' }));
}

describe('LoginPage', () => {
  it('labels the inputs and turns off browser validation', () => {
    setup();
    const email = screen.getByLabelText('Email');
    expect(email).toHaveAttribute('type', 'email');
    expect(screen.getByLabelText('Password')).toHaveAttribute('type', 'password');
    expect(email.closest('form')).toHaveAttribute('novalidate');
  });

  it('shows both field errors, focuses the email (callback ref) and never calls the service', async () => {
    const signIn = vi.fn();
    const { user } = setup({ signIn });
    await fill(user, 'not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password must be at least 8 characters');
    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText('Email')).toHaveFocus();
    expect(signIn).not.toHaveBeenCalled();
  });

  it('shows "required" errors for an empty form', async () => {
    const { user } = setup();
    await fill(user, '', '');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Email is required');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password is required');
  });

  it('focuses the password when only the password is wrong', async () => {
    const { user } = setup();
    await fill(user, 'demo@example.com', 'short');
    expect(screen.queryByTestId('email-error')).not.toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toHaveFocus();
  });

  it('shows an alert for wrong credentials and stays on the page', async () => {
    const { user } = setup();
    await fill(user, 'demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    expect(screen.queryByTestId('email-error')).not.toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
  });

  it('disables the button while the request is pending', async () => {
    let resolve!: (value: null) => void;
    const { user } = setup({ signIn: () => new Promise((r) => (resolve = r)) });
    await fill(user, 'demo@example.com', 'Passw0rd!');
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled();
    resolve(null);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeEnabled();
  });

  it('says so when the request itself fails, and lets the visitor try again', async () => {
    const { user } = setup({ signIn: () => Promise.reject(new Error('offline')) });
    await fill(user, 'demo@example.com', 'Passw0rd!');
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not sign in. Try again.');
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeEnabled();
  });

  it('stores the user and goes to /dashboard on success', async () => {
    const { user } = setup();
    await fill(user, '  DEMO@example.com ', 'Passw0rd!');
    expect(await screen.findByText('dashboard here')).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/dashboard');
    expect(JSON.parse(sessionStorage.getItem(SESSION_KEY)!)).toEqual({ email: 'demo@example.com', name: 'Demo User' });
  });
});
