/**
 * Page frame with NavLink navigation for the six pages, a signed-in status line
 * and an Outlet for nested routes.
 *
 * @author Animesh Kumar Dubey
 */
import { NavLink, Outlet } from 'react-router-dom';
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
 * The page frame: one `<nav>` and an `<Outlet>` where the matched child
 * route renders (React Router 6 nested routes). NavLink marks the current page with class "active" and
 * aria-current="page" for screen readers.
 */
export function Layout() {
  const { user } = useSession();
  return (
    <>
      <header>
        <nav aria-label="Main">
          {NAV_LINKS.map((link) => (
            // `end` on "/" so Home is not "active" on every page.
            <NavLink key={link.to} to={link.to} end={link.to === '/'}>
              {link.label}
            </NavLink>
          ))}
        </nav>
        <span className="session">{user ? `Signed in as ${user.name}` : 'Not signed in'}</span>
      </header>
      <main>
        <Outlet />
      </main>
    </>
  );
}
