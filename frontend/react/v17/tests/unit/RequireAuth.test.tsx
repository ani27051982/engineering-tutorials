/**
 * Unit tests for RequireAuth.
 *
 * @author Animesh Kumar Dubey
 */
import { screen } from '@testing-library/react';
import { Route, Routes } from 'react-router-dom';
import { RequireAuth } from '../../src/auth/RequireAuth';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';

const routes = (
  <Routes>
    <Route
      path="/dashboard"
      element={
        <RequireAuth>
          <p>secret</p>
        </RequireAuth>
      }
    />
    <Route path="/login" element={<p>login page</p>} />
  </Routes>
);

describe('<RequireAuth>', () => {
  it('redirects to /login when signed out', () => {
    renderWithRouter(routes, '/dashboard');
    expect(screen.getByText('login page')).toBeInTheDocument();
    expect(screen.queryByText('secret')).not.toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
  });

  it('renders its children when signed in', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    renderWithRouter(routes, '/dashboard');
    expect(screen.getByText('secret')).toBeInTheDocument();
  });
});
