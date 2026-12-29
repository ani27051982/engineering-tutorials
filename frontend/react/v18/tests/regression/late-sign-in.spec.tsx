/**
 * Named regression: "the sign-in answer that arrives too late".
 *
 * Clicking "Sign in" and leaving the page before the auth service answers used
 * to finish the sign-in anyway: the visitor was signed in and pulled from the
 * page they had chosen to /dashboard. The form must ignore an answer that
 * arrives after it has been left.
 *
 * @author Animesh Kumar Dubey
 */
import { act, screen } from '@testing-library/react';
import { Link } from 'react-router-dom';
import type { User } from '../../src/logic/auth';
import { LoginPage } from '../../src/auth/LoginPage';
import { SESSION_KEY } from '../../src/auth/sessionStore';
import { renderRoutes } from '../helpers/renderApp';

describe('regression: leaving the sign-in page mid-request', () => {
  it.each([
    ['a successful answer', { email: 'demo@example.com', name: 'Demo User' }],
    ['a refusal', null],
  ])('ignores %s that arrives after the page was left', async (_name, late) => {
    let answer!: (user: User | null) => void;
    const authService = { signIn: () => new Promise<User | null>((resolve) => (answer = resolve)) };
    const { user, router } = renderRoutes(
      [
        {
          path: '/login',
          element: (
            <>
              <Link to="/todos">Leave</Link>
              <LoginPage authService={authService} />
            </>
          ),
        },
        { path: '/todos', element: <p>somewhere else</p> },
        { path: '/dashboard', element: <p>dashboard here</p> },
      ],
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
    expect(router.state.location.pathname).toBe('/todos');
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  });
});
