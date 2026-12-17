/**
 * The app shell (pages/_app.tsx) with real pages and the real next/link,
 * driven by a stand-in router instance: clicking a nav link must ask the
 * router for a client-side transition (push), not reload the page.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { AppProps } from 'next/app';
import type { NextComponentType } from 'next';
import TutorialApp from '@/pages/_app';
import HomePage from '@/pages/index';
import TodosPage from '@/pages/todos';
import WhatsNewPage from '@/pages/whats-new';
import { createMockRouter, RouterProvider } from '../helpers/router';

function renderPage(Page: NextComponentType, pathname: string) {
  const router = createMockRouter(pathname);
  const props = { Component: Page, pageProps: {}, router } as unknown as AppProps;
  render(
    <RouterProvider router={router}>
      <TutorialApp {...props} />
    </RouterProvider>,
  );
  return router;
}

describe('navigation', () => {
  it('home names the framework and lists every lesson', () => {
    renderPage(HomePage, '/');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Next.js 12 tutorial');
    const main = screen.getByRole('main');
    expect(within(main).getAllByRole('link').map((a) => a.getAttribute('href'))).toEqual([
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
    const router = renderPage(HomePage, '/');
    const nav = screen.getByRole('navigation');
    await userEvent.click(within(nav).getByRole('link', { name }));
    expect(router.push).toHaveBeenCalledWith(href, href, expect.anything());
  });

  it('every page shares the nav and has one h1', () => {
    renderPage(TodosPage, '/todos');
    expect(screen.getByRole('navigation')).toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Todos' })).toHaveAttribute('aria-current', 'page');
  });

  it("what's new has its heading and at least one live demo", () => {
    renderPage(WhatsNewPage, '/whats-new');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in Next.js 12");
    expect(screen.getAllByTestId('whatsnew-demo')[0]).toBeVisible();
  });
});
