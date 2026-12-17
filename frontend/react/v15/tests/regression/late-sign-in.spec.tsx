/**
 * Named regression: "setState after leaving the sign-in page".
 *
 * Submitting the form and clicking another nav link before the auth
 * service answered used to let the late answer call `setState` on the
 * unmounted LoginPage, which React 15 reports as "Warning: setState(...):
 * Can only update a mounted or mounting component". The page keeps a
 * `mounted` flag (set in componentDidMount, cleared in
 * componentWillUnmount) and ignores answers that arrive after it is gone.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen } from '@testing-library/dom';
import { Link, Route, Switch } from 'react-router-dom';
import type { User } from '../../src/logic/auth';
import { LoginPage } from '../../src/auth/LoginPage';
import { renderWithRouter } from '../helpers/renderApp';

describe('regression: leaving the sign-in page mid-request', () => {
  it('ignores the late answer instead of updating an unmounted page', async () => {
    let answer!: (user: User | null) => void;
    const authService = { signIn: () => new Promise<User | null>((resolve) => (answer = resolve)) };
    const { user } = renderWithRouter(
      <div>
        <Link to="/todos">Leave</Link>
        <Switch>
          <Route path="/login" render={(routeProps) => <LoginPage {...routeProps} authService={authService} />} />
          <Route path="/todos" render={() => <p>somewhere else</p>} />
        </Switch>
      </div>,
      '/login',
    );
    await user.type(screen.getByLabelText('Email'), 'demo@example.com');
    await user.type(screen.getByLabelText('Password'), 'WrongPass1');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    await user.click(screen.getByRole('link', { name: 'Leave' }));
    expect(screen.getByText('somewhere else')).toBeInTheDocument();

    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    answer(null); // "Invalid email or password", for a page that is gone
    await new Promise((r) => setTimeout(r, 0));
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  });
});
