/**
 * Unit tests for PrivateRoute.
 *
 * @author Animesh Kumar Dubey
 */
import { screen } from '@testing-library/react';
import React from 'react';
import { Route, Switch } from 'react-router-dom';
import { PrivateRoute } from '../../src/auth/PrivateRoute';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';

const routes = (
  <Switch>
    <PrivateRoute path="/dashboard">
      <p>secret</p>
    </PrivateRoute>
    <Route path="/login">
      <p>login page</p>
    </Route>
  </Switch>
);

describe('<PrivateRoute>', () => {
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
