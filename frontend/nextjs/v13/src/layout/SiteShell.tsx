/**
 * Server Component rendering the body contents: the header navigation, the main
 * content and the route announcer fix.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { AnnouncerRoleFix } from './AnnouncerRoleFix';
import { Nav } from './Nav';

/**
 * Everything inside <body>: nav and main. A Server Component that renders two
 * Client Components (Nav, AnnouncerRoleFix); kept apart from app/layout.tsx so
 * tests can render it without an <html> element.
 */
export function SiteShell({ children }: { children: ReactNode }) {
  return (
    <>
      <header className="site-header">
        <Nav />
      </header>
      <main className="site-main">{children}</main>
      <AnnouncerRoleFix />
    </>
  );
}
