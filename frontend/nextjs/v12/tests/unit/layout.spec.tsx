/**
 * Unit tests for layout.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen, within } from '@testing-library/react';
import { AnnouncerRoleFix, demoteRouteAnnouncer } from '@/layout/AnnouncerRoleFix';
import { Nav } from '@/layout/Nav';
import { RouteProgress } from '@/layout/RouteProgress';
import { createMockRouter, RouterProvider } from '../helpers/router';

describe('Nav', () => {
  it('links to every lesson with the exact names', () => {
    render(<Nav />);
    const nav = screen.getByRole('navigation');
    const links = within(nav).getAllByRole('link');
    expect(links.map((a) => a.textContent)).toEqual(['Home', 'Todos', 'Catalog', 'Sign in', 'Dashboard', "What's new"]);
    expect(links.map((a) => a.getAttribute('href'))).toEqual(['/', '/todos', '/catalog', '/login', '/dashboard', '/whats-new']);
  });

  it('marks the current page', () => {
    render(
      <RouterProvider router={createMockRouter('/catalog')}>
        <Nav />
      </RouterProvider>,
    );
    expect(screen.getByRole('link', { name: 'Catalog' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('link', { name: 'Home' })).not.toHaveAttribute('aria-current');
  });
});

describe('RouteProgress', () => {
  it('shows a loading line while navigating to the catalogue', () => {
    const router = createMockRouter('/');
    render(
      <RouterProvider router={router}>
        <RouteProgress />
      </RouterProvider>,
    );
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    act(() => router.events.emit('routeChangeStart', '/catalog'));
    expect(screen.getByRole('status')).toHaveTextContent('Loading products…');
    act(() => router.events.emit('routeChangeComplete', '/catalog'));
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});

describe('route announcer role fix', () => {
  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('removes role="alert" from the Pages Router announcer and keeps aria-live', () => {
    document.body.innerHTML =
      '<next-route-announcer><p id="__next-route-announcer__" role="alert" aria-live="assertive"></p></next-route-announcer>';
    expect(demoteRouteAnnouncer()).toBe(true);
    const announcer = document.getElementById('__next-route-announcer__')!;
    expect(announcer).not.toHaveAttribute('role');
    expect(announcer).toHaveAttribute('aria-live', 'assertive');
  });

  it('also finds an announcer inside a shadow root (the App Router puts it there)', () => {
    const host = document.createElement('next-route-announcer');
    const inner = document.createElement('div');
    inner.id = '__next-route-announcer__';
    inner.setAttribute('role', 'alert');
    host.attachShadow({ mode: 'open' }).appendChild(inner);
    document.body.appendChild(host);
    expect(demoteRouteAnnouncer()).toBe(true);
    expect(inner).not.toHaveAttribute('role');
    expect(inner).toHaveAttribute('aria-live', 'assertive');
  });

  it('waits for an announcer that is mounted later', async () => {
    render(<AnnouncerRoleFix />);
    const late = document.createElement('p');
    late.id = '__next-route-announcer__';
    late.setAttribute('role', 'alert');
    document.body.appendChild(late);
    await act(async () => {
      await Promise.resolve();
    });
    expect(late).not.toHaveAttribute('role');
  });
});
