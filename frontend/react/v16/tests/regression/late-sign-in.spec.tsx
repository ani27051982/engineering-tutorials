/**
 * Named regression: "the sign-in answer that arrives too late".
 *
 * Clicking "Sign in" and leaving the page before the auth service answers used
 * to finish the sign-in anyway: the visitor was signed in and pulled from the
 * page they had chosen to /dashboard, and React warned
 * "Can't perform a React state update on an unmounted component". The form must ignore an answer that
 * arrives after it has been left.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { act, screen } from '@testing-library/react';
import { Link, Route, Switch } from 'react-router-dom';
import type { User } from '../../src/logic/auth';
import { LoginPage } from '../../src/auth/LoginPage';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';

describe('regression: leaving the sign-in page mid-request', () => {
  it.each([
    ['a successful answer', { email: 'demo@example.com', name: 'Demo User' }],
    ['a refusal', null],
  ])('ignores %s that arrives after the page was left', async (_name, late) => {
    let answer!: (user: User | null) => void;
    const authService = { signIn: () => new Promise<User | null>((resolve) => (answer = resolve)) };
    const { user } = renderWithRouter(
      <>
        <Link to="/todos">Leave</Link>
        <Switch>
          <Route path="/login">
            <LoginPage authService={authService} />
          </Route>
          <Route path="/todos">
            <p>somewhere else</p>
          </Route>
        </Switch>
      </>,
      '/login',
    );
    await user.type(screen.getByLabelText('Email'), 'demo@example.com');
    await user.type(screen.getByLabelText('Password'), 'Passw0rd!');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    await user.click(screen.getByRole('link', { name: 'Leave' }));
    expect(screen.getByText('somewhere else')).toBeInTheDocument();

    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    await act(async () => {
      answer(late);
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.getByTestId('location')).toHaveTextContent('/todos');
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  });
});
