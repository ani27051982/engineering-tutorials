/**
 * Session-connected React Router 4 route guard that renders the page when
 * signed in or redirects to /login.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import { Redirect, Route } from 'react-router-dom';
import { withSession, type SessionProps } from './session';

/** Props for {@link PrivateRoute}: the path and the component to protect. */
export interface PrivateRouteProps {
  path: string;
  // `any` props: the protected page receives the router props (history, ...).
  component: React.ComponentClass<any>;
}

/**
 * Route guard, React Router 4 style: a `<Route>` whose `render` prop shows
 * the page when signed in and a `<Redirect>` to /login otherwise.
 *
 * ```tsx
 * <PrivateRoute path="/dashboard" component={DashboardPage} />
 * ```
 *
 * `<Redirect>` without `push` replaces the history entry, so Back does not
 * bounce the visitor straight into the guard again.
 */
class PrivateRouteView extends Component<PrivateRouteProps & SessionProps, {}> {
  static propTypes = {
    path: PropTypes.string.isRequired,
    component: PropTypes.func.isRequired,
    user: PropTypes.object,
  };

  render() {
    const { path, component: Page, user } = this.props;
    return <Route path={path} render={(routeProps) => (user ? <Page {...routeProps} /> : <Redirect to="/login" />)} />;
  }
}

/** The guard, connected to the session. */
export const PrivateRoute = withSession<PrivateRouteProps>(PrivateRouteView);
