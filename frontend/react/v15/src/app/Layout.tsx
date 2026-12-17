/**
 * Session-connected page frame with NavLink navigation for the six pages and a
 * signed-in status line.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import { NavLink } from 'react-router-dom';
import { withSession, type SessionProps } from '../auth/session';

/** The six links every page shows, in the order the contract lists them. */
export const NAV_LINKS: { to: string; label: string }[] = [
  { to: '/', label: 'Home' },
  { to: '/todos', label: 'Todos' },
  { to: '/catalog', label: 'Catalog' },
  { to: '/login', label: 'Sign in' },
  { to: '/dashboard', label: 'Dashboard' },
  { to: '/whats-new', label: "What's new" },
];

/** Props for {@link Layout}: the current page, plus the session from withSession. */
export interface LayoutProps extends SessionProps {
  children?: React.ReactNode;
}

/**
 * The page frame: one `<nav>` and the current page as `children`.
 * NavLink adds class "active" and aria-current="page" to the current link.
 *
 * Deliberately a plain `Component`, not a `PureComponent`: React Router 4
 * passes the location through legacy context, and a `shouldComponentUpdate`
 * returning false here would leave the active link stale.
 */
class LayoutView extends Component<LayoutProps, {}> {
  static propTypes = { children: PropTypes.node, user: PropTypes.object };

  render() {
    const { user, children } = this.props;
    return (
      <div>
        <header>
          <nav aria-label="Main">
            {NAV_LINKS.map((link) => (
              // `exact` on "/" so Home is not "active" on every page.
              <NavLink key={link.to} to={link.to} exact={link.to === '/'}>
                {link.label}
              </NavLink>
            ))}
          </nav>
          <span className="session">{user ? `Signed in as ${user.name}` : 'Not signed in'}</span>
        </header>
        <main>{children}</main>
      </div>
    );
  }
}

/** The layout, connected to the session (for the "Signed in as" line). */
export const Layout = withSession<{ children?: React.ReactNode }>(LayoutView);
