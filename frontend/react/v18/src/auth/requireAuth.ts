/**
 * React Router loader that guards the dashboard by redirecting to the login
 * page when the session store has no user.
 *
 * @author Animesh Kumar Dubey
 */
import { redirect } from 'react-router-dom';
import { sessionStore, type SessionStore } from './sessionStore';

/**
 * The dashboard guard, written as a React Router 6.4+ *loader*.
 *
 * Loaders run before the route renders, so a signed-out visitor never sees a
 * flash of the protected page: the router redirects to /login first.
 * (React 17's folder does the same job with a `<RequireAuth>` component.)
 */
export function makeRequireAuth(store: SessionStore = sessionStore) {
  return function requireAuth() {
    if (!store.getSnapshot()) throw redirect('/login');
    return null;
  };
}

/** The guard the app's routes use. */
export const requireAuth = makeRequireAuth();
