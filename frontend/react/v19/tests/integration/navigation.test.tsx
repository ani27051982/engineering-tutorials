/**
 * Integration tests for navigation.
 *
 * @author Animesh Kumar Dubey
 */
import { act, screen, within } from '@testing-library/react';
import { renderApp } from '../helpers/renderApp';
import { mockFetch } from '../helpers/mockFetch';

describe('navigation (the app with its real routes)', () => {
  beforeEach(() => {
    mockFetch();
  });
  afterEach(() => vi.unstubAllGlobals());

  it('the nav reaches every public lesson client-side', async () => {
    const { router } = await renderApp('/');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('React 19 tutorial');
    const pages: [string, string, string][] = [
      ['Todos', '/todos', 'Todos'],
      ['Catalog', '/catalog', 'Catalog'],
      ['Sign in', '/login', 'Sign in'],
      ["What's new", '/whats-new', "What's new in React 19"],
      ['Home', '/', 'React 19 tutorial'],
    ];
    for (const [link, path, heading] of pages) {
      const anchor = within(screen.getByRole('navigation')).getByRole('link', { name: link });
      // Awaited act, not user.click(): the catalog suspends on use(), and
      // React 19 only retries it when the surrounding act is awaited.
      await act(async () => anchor.click());
      expect(router.state.location.pathname).toBe(path);
      expect(await screen.findByRole('heading', { level: 1, name: heading })).toBeInTheDocument();
    }
  });

  it('deep links render the matching page', async () => {
    await renderApp('/catalog');
    expect(await screen.findByRole('heading', { level: 1, name: 'Catalog' })).toBeInTheDocument();
  });

  it('unknown paths show a not-found page inside the layout', async () => {
    await renderApp('/nope');
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeInTheDocument();
    expect(screen.getByRole('navigation')).toBeInTheDocument();
  });

  it("what's new renders its live demos", async () => {
    await renderApp('/whats-new');
    expect(await screen.findByRole('heading', { level: 1, name: "What's new in React 19" })).toBeInTheDocument();
    expect(screen.getAllByTestId('whatsnew-demo')[0]).toBeVisible();
  });
});
