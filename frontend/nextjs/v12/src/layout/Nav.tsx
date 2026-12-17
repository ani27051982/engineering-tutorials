/**
 * Main site navigation using Next.js 12 Link with child anchors and marking the
 * current page with aria-current.
 *
 * @author Animesh Kumar Dubey
 */
import Link from 'next/link';
import { useRouter } from 'next/router';
import { NAV_LINKS } from './site';

/**
 * The site navigation. In Next.js 12, `<Link>` wraps its own `<a>` child and
 * adds client-side navigation and prefetching to it (13 renders the `<a>` itself).
 */
export function Nav() {
  // useRouter() is null outside a Next.js app (for example in a unit test).
  const pathname = useRouter()?.pathname;
  return (
    <nav aria-label="Main">
      <ul className="nav">
        {NAV_LINKS.map(({ href, label }) => (
          <li key={href}>
            <Link href={href}>
              <a aria-current={pathname === href ? 'page' : undefined}>{label}</a>
            </Link>
          </li>
        ))}
      </ul>
    </nav>
  );
}
