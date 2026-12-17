/**
 * Unit tests for layout.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen, within } from '@testing-library/react';
import { usePathname } from 'next/navigation';
import { AnnouncerRoleFix, demoteRouteAnnouncer } from '@/layout/AnnouncerRoleFix';
import { Nav } from '@/layout/Nav';
import HomePage from '@/app/page';
import NotFound from '@/app/not-found';

jest.mock('next/navigation', () => ({ usePathname: jest.fn(() => '/') }));

describe('Nav', () => {
  it('links to every lesson with the exact names, with no nested <a>', () => {
    render(<Nav />);
    const links = within(screen.getByRole('navigation')).getAllByRole('link');
    expect(links.map((a) => a.textContent)).toEqual(['Home', 'Todos', 'Catalog', 'Sign in', 'Dashboard', "What's new"]);
    expect(links.map((a) => a.getAttribute('href'))).toEqual(['/', '/todos', '/catalog', '/login', '/dashboard', '/whats-new']);
    expect(screen.getByRole('navigation').querySelectorAll('a a')).toHaveLength(0);
  });

  it('marks the current page from usePathname()', () => {
    jest.mocked(usePathname).mockReturnValue('/catalog');
    render(<Nav />);
    expect(screen.getByRole('link', { name: 'Catalog' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('link', { name: 'Home' })).not.toHaveAttribute('aria-current');
  });
});

describe('pages without data', () => {
  it('home names the framework and links each lesson', () => {
    render(<HomePage />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Next.js 14 tutorial');
    expect(screen.getAllByRole('link')).toHaveLength(5);
  });

  it('not-found offers a way home', () => {
    render(<NotFound />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Page not found');
    expect(screen.getByRole('link')).toHaveAttribute('href', '/');
  });
});

describe('route announcer role fix', () => {
  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('removes role="alert" from the App Router announcer in its shadow root', () => {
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

  it('returns false while there is no announcer', () => {
    expect(demoteRouteAnnouncer()).toBe(false);
  });

  it('keeps watching for announcers mounted later', async () => {
    render(<AnnouncerRoleFix />);
    for (let i = 0; i < 2; i += 1) {
      document.querySelector('next-route-announcer')?.remove();
      const host = document.createElement('next-route-announcer');
      const inner = document.createElement('div');
      inner.id = '__next-route-announcer__';
      inner.setAttribute('role', 'alert');
      host.attachShadow({ mode: 'open' }).appendChild(inner);
      document.body.appendChild(host);
      await act(async () => {
        await Promise.resolve();
      });
      expect(inner).not.toHaveAttribute('role');
    }
  });
});
