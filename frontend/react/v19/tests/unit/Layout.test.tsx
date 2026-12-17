/**
 * Unit tests for Layout.
 *
 * @author Animesh Kumar Dubey
 */
import { screen, within } from '@testing-library/react';
import { renderRoutes } from '../helpers/renderApp';
import { createSessionStore } from '../../src/auth/sessionStore';
import { HomePage } from '../../src/app/HomePage';
import { Layout } from '../../src/app/Layout';

async function renderAt(path: string) {
  await renderRoutes(
    [{ path: '/', element: <Layout />, children: [{ index: true, element: <HomePage /> }, { path: '*', element: <p>page</p> }] }],
    path,
  );
}

describe('Layout and HomePage', () => {
  it('renders exactly one nav with the six lesson links', async () => {
    await renderAt('/');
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

  it('marks only the current page as active', async () => {
    await renderAt('/catalog');
    const nav = screen.getByRole('navigation');
    expect(within(nav).getByRole('link', { name: 'Catalog' })).toHaveAttribute('aria-current', 'page');
    expect(within(nav).getByRole('link', { name: 'Home' })).not.toHaveAttribute('aria-current');
  });

  it('shows who is signed in', async () => {
    createSessionStore(sessionStorage).signIn({ email: 'demo@example.com', name: 'Demo User' });
    await renderAt('/');
    expect(screen.getByText('Signed in as Demo User')).toBeInTheDocument();
  });

  it('home page names the version and links every lesson', async () => {
    await renderAt('/');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('React 19 tutorial');
    expect(within(screen.getByRole('main')).getAllByRole('link')).toHaveLength(5);
  });
});
