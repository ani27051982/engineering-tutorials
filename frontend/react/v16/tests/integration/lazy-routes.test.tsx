/**
 * Route-level code splitting: the catalog, dashboard and What's new pages
 * are React.lazy components. On the first visit the <Suspense> fallback
 * shows while the chunk loads. (This file runs in a fresh module graph, so
 * no lazy page has been loaded yet.)
 *
 * @author Animesh Kumar Dubey
 */
import { screen } from '@testing-library/react';
import { mockFetch } from '../helpers/mockFetch';
import { renderApp } from '../helpers/renderApp';

describe('lazy routes', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows the Suspense fallback, then the lazily loaded page', async () => {
    mockFetch();
    renderApp('/catalog');
    expect(screen.getByText('Loading page…')).toBeInTheDocument();
    expect(await screen.findByRole('heading', { level: 1, name: 'Catalog' })).toBeInTheDocument();
    expect(screen.queryByText('Loading page…')).not.toBeInTheDocument();
  });

  it('a crash inside a page is caught by the error boundary, the nav survives', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    // An unexpected payload: the products "list" is not an array.
    vi.stubGlobal('fetch', async () => new Response('{"oops": true}', { status: 200 }));
    renderApp('/catalog');
    expect(await screen.findByText(/Something went wrong/)).toBeInTheDocument();
    expect(screen.getByRole('navigation')).toBeInTheDocument();
    vi.restoreAllMocks();
  });
});
