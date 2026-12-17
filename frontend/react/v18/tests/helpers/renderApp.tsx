/**
 * Render helpers: mount routes in a memory router (no real URL bar in jsdom)
 * with the same future flags the app uses.
 *
 * @author Animesh Kumar Dubey
 */
import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider, type RouteObject } from 'react-router-dom';
import { providerFuture, routerFuture, routes } from '../../src/app/routes';

/** Renders any route table at `path`; returns the router to inspect the location. */
export function renderRoutes(table: RouteObject[], path: string) {
  const router = createMemoryRouter(table, { initialEntries: [path], future: routerFuture });
  const user = userEvent.setup();
  const utils = render(<RouterProvider router={router} future={providerFuture} />);
  return { ...utils, router, user };
}

/** Renders the whole app (the real route table, layout and pages) at `path`. */
export function renderApp(path = '/') {
  return renderRoutes(routes, path);
}
