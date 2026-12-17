/**
 * React Router 5 route guard that renders its children when signed in or
 * redirects to /login.
 *
 * @author Animesh Kumar Dubey
 */
import React, { type ReactNode } from 'react';
import { Redirect, Route, type RouteProps } from 'react-router-dom';
import { useSession } from './session';

/** Props for {@link PrivateRoute}: a normal `<Route>`'s props plus the protected children. */
export interface PrivateRouteProps extends Omit<RouteProps, 'render' | 'component' | 'children'> {
  children: ReactNode;
}

/**
 * Route guard, React Router 5 style: a `<Route>` whose `render` prop shows
 * the children when signed in and a `<Redirect>` to /login otherwise.
 *
 * ```tsx
 * <PrivateRoute path="/dashboard"><DashboardPage /></PrivateRoute>
 * ```
 *
 * React Router 6 (see ../v17) removed `render` and `<Redirect>`; the guard
 * there is a `<RequireAuth>` component that renders `<Navigate>`.
 */
export function PrivateRoute({ children, ...rest }: PrivateRouteProps) {
  const { user } = useSession();
  // <Redirect> without `push` replaces the history entry, so Back does
  // not bounce the visitor straight into the guard again.
  return <Route {...rest} render={() => (user ? children : <Redirect to="/login" />)} />;
}
