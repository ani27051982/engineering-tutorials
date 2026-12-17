/**
 * Integration tests for navigation.
 *
 * @author Animesh Kumar Dubey
 */
import { screen, within } from '@testing-library/react';
import { renderApp } from '../helpers/renderApp';
import { mockFetch } from '../helpers/mockFetch';

describe('navigation (the app with its real routes)', () => {
  beforeEach(() => {
    mockFetch();
  });
  afterEach(() => vi.unstubAllGlobals());

  it('the nav reaches every public lesson client-side', async () => {
    const { user } = renderApp('/');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('React 17 tutorial');
    const pages: [string, string, string][] = [
      ['Todos', '/todos', 'Todos'],
      ['Catalog', '/catalog', 'Catalog'],
      ['Sign in', '/login', 'Sign in'],
      ["What's new", '/whats-new', "What's new in React 17"],
      ['Home', '/', 'React 17 tutorial'],
    ];
    for (const [link, path, heading] of pages) {
      await user.click(within(screen.getByRole('navigation')).getByRole('link', { name: link }));
      expect(screen.getByTestId('location')).toHaveTextContent(new RegExp(`^${path}$`));
      expect(await screen.findByRole('heading', { level: 1, name: heading })).toBeInTheDocument();
    }
  });

  it('deep links render the matching page', async () => {
    renderApp('/catalog');
    expect(await screen.findByRole('heading', { level: 1, name: 'Catalog' })).toBeInTheDocument();
  });

  it('unknown paths show a not-found page inside the layout', async () => {
    renderApp('/nope');
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeInTheDocument();
    expect(screen.getByRole('navigation')).toBeInTheDocument();
  });

  it("what's new renders its live demos", async () => {
    renderApp('/whats-new');
    expect(await screen.findByRole('heading', { level: 1, name: "What's new in React 17" })).toBeInTheDocument();
    expect(screen.getAllByTestId('whatsnew-demo')[0]).toBeVisible();
  });
});
