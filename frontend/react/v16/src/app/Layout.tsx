/**
 * Page frame with NavLink navigation for the six pages and a signed-in status
 * line read from the session hook.
 *
 * @author Animesh Kumar Dubey
 */
import React, { type ReactNode } from 'react';
import { NavLink } from 'react-router-dom';
import { useSession } from '../auth/session';

/** The six links every page shows, in the order the contract lists them. */
export const NAV_LINKS: { to: string; label: string }[] = [
  { to: '/', label: 'Home' },
  { to: '/todos', label: 'Todos' },
  { to: '/catalog', label: 'Catalog' },
  { to: '/login', label: 'Sign in' },
  { to: '/dashboard', label: 'Dashboard' },
  { to: '/whats-new', label: "What's new" },
];

/**
 * The page frame: one `<nav>` and the current page as `children`.
 * NavLink adds class "active" and aria-current="page" to the current link.
 */
export function Layout({ children }: { children: ReactNode }) {
  const { user } = useSession();
  return (
    <>
      <header>
        <nav aria-label="Main">
          {NAV_LINKS.map((link) => (
            // `exact` on "/" so Home is not "active" on every page (v6 calls it `end`).
            <NavLink key={link.to} to={link.to} exact={link.to === '/'}>
              {link.label}
            </NavLink>
          ))}
        </nav>
        <span className="session">{user ? `Signed in as ${user.name}` : 'Not signed in'}</span>
      </header>
      <main>{children}</main>
    </>
  );
}
