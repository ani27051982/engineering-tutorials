/**
 * Unit tests for PrivateRoute.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import { screen } from '@testing-library/dom';
import { Route, Switch } from 'react-router-dom';
import { PrivateRoute } from '../../src/auth/PrivateRoute';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';

class Secret extends Component<{}, {}> {
  render() {
    return <p>secret</p>;
  }
}

const routes = (
  <Switch>
    <PrivateRoute path="/dashboard" component={Secret} />
    <Route path="/login" render={() => <p>login page</p>} />
  </Switch>
);

describe('<PrivateRoute>', () => {
  it('redirects to /login when signed out', () => {
    renderWithRouter(routes, '/dashboard');
    expect(screen.getByText('login page')).toBeInTheDocument();
    expect(screen.queryByText('secret')).not.toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login');
  });

  it('renders the protected component when signed in', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    renderWithRouter(routes, '/dashboard');
    expect(screen.getByText('secret')).toBeInTheDocument();
  });
});
