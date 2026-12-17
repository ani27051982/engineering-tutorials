/**
 * Render helpers: mount the app (or any element) inside a MemoryRouter
 * (jsdom has no real URL bar to drive) and the session provider, exactly as
 * main.tsx does with BrowserRouter.
 *
 * @author Animesh Kumar Dubey
 */
import userEvent from '@testing-library/user-event';
import React, { type ReactElement } from 'react';
import { MemoryRouter, Route } from 'react-router-dom';
import { App } from '../../src/app/App';
import { createSessionStore, SessionProvider, type SessionStore } from '../../src/auth/session';
import { render } from './render';

/** Renders `ui` at `path` with a router and a session; returns user-event and the store too. */
export function renderWithRouter(ui: ReactElement<unknown>, path = '/', store: SessionStore = createSessionStore(sessionStorage)) {
  const user = userEvent.setup();
  const utils = render(
    // React Router 4's Router accepts exactly one child, and React 15 has no
    // fragments, hence the <div>.
    <MemoryRouter initialEntries={[path]}>
      <SessionProvider store={store}>
        <div>
          {ui}
          {/* Renders the current path, so tests can assert where the router went. */}
          <Route render={({ location }) => <div data-testid="location">{location.pathname}</div>} />
        </div>
      </SessionProvider>
    </MemoryRouter>,
  );
  return { ...utils, user, store };
}

/** Renders the whole app (the real routes, layout and pages) at `path`. */
export function renderApp(path = '/') {
  return renderWithRouter(<App />, path);
}
