/**
 * Unit tests for Layout.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen, within } from '@testing-library/react';
import { Route, Switch } from 'react-router-dom';
import { SESSION_KEY } from '../../src/auth/session';
import { renderWithRouter } from '../helpers/renderApp';
import { HomePage } from '../../src/app/HomePage';
import { Layout } from '../../src/app/Layout';

function renderAt(path: string) {
  renderWithRouter(
    <Layout>
      <Switch>
        <Route exact path="/">
          <HomePage />
        </Route>
        <Route>
          <p>page</p>
        </Route>
      </Switch>
    </Layout>,
    path,
  );
}

describe('Layout and HomePage', () => {
  it('renders exactly one nav with the six lesson links', () => {
    renderAt('/');
    const nav = screen.getByRole('navigation');
    expect(within(nav).getAllByRole('link').map((a) => [a.textContent, a.getAttribute('href')])).toEqual([
      ['Home', '/'],
      ['Todos', '/todos'],
      ['Catalog', '/catalog'],
      ['Sign in', '/login'],
      ['Dashboard', '/dashboard'],
      ["What's new", '/whats-new'],
    ]);
  });

  it('marks only the current page as active', () => {
    renderAt('/catalog');
    const nav = screen.getByRole('navigation');
    expect(within(nav).getByRole('link', { name: 'Catalog' })).toHaveAttribute('aria-current', 'page');
    expect(within(nav).getByRole('link', { name: 'Home' })).not.toHaveAttribute('aria-current');
  });

  it('shows who is signed in', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    renderAt('/');
    expect(screen.getByText('Signed in as Demo User')).toBeInTheDocument();
  });

  it('home page names the version and links every lesson', () => {
    renderAt('/');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('React 16 tutorial');
    expect(within(screen.getByRole('main')).getAllByRole('link')).toHaveLength(5);
  });
});
