/**
 * Client site navigation that highlights the current page with usePathname and
 * aria-current using Next.js Link.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { NAV_LINKS } from './site';

/**
 * The site navigation. A Client Component only because it highlights the
 * current page with usePathname(); the links themselves would work in a
 * Server Component. Since Next.js 13, `<Link>` renders the `<a>` itself.
 */
export function Nav() {
  const pathname = usePathname();
  return (
    <nav aria-label="Main">
      <ul className="nav">
        {NAV_LINKS.map(({ href, label }) => (
          <li key={href}>
            <Link href={href} aria-current={pathname === href ? 'page' : undefined}>
              {label}
            </Link>
          </li>
        ))}
      </ul>
    </nav>
  );
}
