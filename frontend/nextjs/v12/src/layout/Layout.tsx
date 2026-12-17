/**
 * Page frame that renders the header with navigation and route progress, the
 * main content and the announcer fix.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { AnnouncerRoleFix } from './AnnouncerRoleFix';
import { Nav } from './Nav';
import { RouteProgress } from './RouteProgress';

/** The frame around every page: nav, route progress and the page itself. */
export function Layout({ children }: { children: ReactNode }) {
  return (
    <>
      <header className="site-header">
        <Nav />
        <RouteProgress />
      </header>
      <main className="site-main">{children}</main>
      <AnnouncerRoleFix />
    </>
  );
}
