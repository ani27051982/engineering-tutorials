/**
 * The site shell with real pages and the real App Router next/link. Since
 * 15.3 Link dispatches straight to the router's action queue instead of
 * calling router.push, so the test watches that dispatch: clicking a nav
 * link must start a client-side navigation, not reload the page.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, within } from '@testing-library/react';
import { dispatchNavigateAction } from 'next/dist/client/components/app-router-instance';
import userEvent from '@testing-library/user-event';
import type { ReactElement } from 'react';
import HomePage from '@/app/page';
import TodosPage from '@/app/todos/page';
import WhatsNewPage from '@/app/whats-new/page';
import { SiteShell } from '@/layout/SiteShell';
import { AppRouterProvider, createMockAppRouter } from '../helpers/router';

let mockPathname = '/';
// Only Link's dispatch is needed; the real module has import cycles.
jest.mock('next/dist/client/components/app-router-instance', () => ({ dispatchNavigateAction: jest.fn() }));
jest.mock('next/server', () => ({ ...jest.requireActual('next/server'), after: jest.fn() }));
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
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Next.js 15 tutorial');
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
    renderPage(<HomePage />, '/');
    await userEvent.click(within(screen.getByRole('navigation')).getByRole('link', { name }));
    expect(dispatchNavigateAction).toHaveBeenLastCalledWith(href, 'push', true, expect.anything());
  });

  it('every page shares the nav and has one h1', () => {
    renderPage(<TodosPage />, '/todos');
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Todos' })).toHaveAttribute('aria-current', 'page');
  });

  it("what's new awaits its searchParams, shows its heading and live demos", async () => {
    renderPage(await WhatsNewPage({ searchParams: Promise.resolve({ name: 'Ada' }) }), '/whats-new');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in Next.js 15");
    expect(screen.getAllByTestId('whatsnew-demo')[0]).toBeVisible();
    expect(screen.getByTestId('greeting')).toHaveTextContent('Hello, Ada!');
  });
});
