/**
 * The site shell with real pages and the real next/link, driven by a
 * stand-in App Router: clicking a nav link must ask the router for a
 * client-side navigation (push), not reload the page.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactElement } from 'react';
import HomePage from '@/app/page';
import TodosPage from '@/app/todos/page';
import WhatsNewPage from '@/app/whats-new/page';
import { SiteShell } from '@/layout/SiteShell';
import { AppRouterProvider, createMockAppRouter } from '../helpers/router';

// React 18.2 in jsdom cannot render async Server Components, so the slow part
// is replaced by a component that suspends forever: exactly the state the
// browser is in while that part is still streaming.
jest.mock('@/whats-new/SlowServerData', () => {
  const { lazy } = jest.requireActual('react');
  return { SlowServerData: lazy(() => new Promise(() => undefined)) };
});

let mockPathname = '/';
jest.mock('next/navigation', () => ({
  usePathname: () => mockPathname,
  useRouter: () => ({ refresh: jest.fn() }),
}));

function renderPage(page: ReactElement, pathname: string) {
  mockPathname = pathname;
  const router = createMockAppRouter();
  render(
    <AppRouterProvider router={router}>
      <SiteShell>{page}</SiteShell>
    </AppRouterProvider>,
  );
  return router;
}

describe('navigation', () => {
  it('home names the framework and lists every lesson', () => {
    renderPage(<HomePage />, '/');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Next.js 13 tutorial');
    expect(within(screen.getByRole('main')).getAllByRole('link').map((a) => a.getAttribute('href'))).toEqual([
      '/todos',
      '/catalog',
      '/login',
      '/dashboard',
      '/whats-new',
    ]);
  });

  it.each([
    ['Todos', '/todos'],
    ['Catalog', '/catalog'],
    ['Sign in', '/login'],
    ['Dashboard', '/dashboard'],
    ["What's new", '/whats-new'],
  ])('the %s nav link navigates client-side to %s', async (name, href) => {
    const router = renderPage(<HomePage />, '/');
    await userEvent.click(within(screen.getByRole('navigation')).getByRole('link', { name }));
    expect(router.push).toHaveBeenCalledWith(href, expect.anything());
  });

  it('every page shares the nav and has one h1', () => {
    renderPage(<TodosPage />, '/todos');
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Todos' })).toHaveAttribute('aria-current', 'page');
  });

  it("what's new streams: the first demo is there before the slow part resolves", () => {
    renderPage(<WhatsNewPage />, '/whats-new');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in Next.js 13");
    expect(screen.getAllByTestId('whatsnew-demo')[0]).toBeVisible();
    expect(screen.getByTestId('server-time')).toBeInTheDocument();
    expect(screen.getByTestId('stream-fallback')).toHaveTextContent('Waiting for slow server data…');
  });
});
