/**
 * Render helpers: mount routes in a memory router (no real URL bar in
 * jsdom), optionally with another session store provided through context.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, type RenderResult } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider, type RouteObject } from 'react-router';
import { routes } from '../../src/app/routes';
import { SessionStoreContext } from '../../src/auth/session';
import { sessionStore as appStore, type SessionStore } from '../../src/auth/sessionStore';

/**
 * Renders any route table at `path`; returns the router to inspect the location.
 *
 * Async on purpose: pages that `use()` a promise suspend, and React 19 only
 * retries a component that suspended inside `act` if that `act` is awaited
 * (a plain `render()` warns "A component suspended inside an `act` scope"
 * and the page stays on its fallback).
 */
export async function renderRoutes(table: RouteObject[], path: string, store: SessionStore = appStore) {
  const router = createMemoryRouter(table, { initialEntries: [path] });
  const user = userEvent.setup();
  let utils!: RenderResult;
  await act(async () => {
    utils = render(
      // React 19: the context object itself is the provider.
      <SessionStoreContext value={store}>
        <RouterProvider router={router} />
      </SessionStoreContext>,
    );
  });
  return { ...utils, router, user };
}

/** Renders the whole app (the real route table, layout and pages) at `path`. */
export async function renderApp(path = '/') {
  return renderRoutes(routes, path);
}
