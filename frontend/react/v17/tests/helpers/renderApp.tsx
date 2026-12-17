/**
 * Render helpers: mount the app (or any element) inside a MemoryRouter
 * (jsdom has no real URL bar to drive) and the session provider, exactly as
 * main.tsx does with BrowserRouter.
 *
 * @author Animesh Kumar Dubey
 */
import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactElement } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { App, routerFuture } from '../../src/app/App';
import { SessionProvider } from '../../src/auth/session';

/** Renders the current path, so tests can assert where the router went. */
function LocationProbe() {
  return <div data-testid="location">{useLocation().pathname}</div>;
}

/** Renders `ui` at `path` with a router and a session; returns user-event too. */
export function renderWithRouter(ui: ReactElement, path = '/') {
  const user = userEvent.setup();
  const utils = render(
    <MemoryRouter initialEntries={[path]} future={routerFuture}>
      <SessionProvider>
        {ui}
        <LocationProbe />
      </SessionProvider>
    </MemoryRouter>,
  );
  return { ...utils, user };
}

/** Renders the whole app (the real routes, layout and pages) at `path`. */
export function renderApp(path = '/') {
  return renderWithRouter(<App />, path);
}
