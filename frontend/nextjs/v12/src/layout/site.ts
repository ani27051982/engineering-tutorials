/**
 * What the pages call this app; must match e2e.json.
 *
 * @author Animesh Kumar Dubey
 */
export const FRAMEWORK_TITLE = 'Next.js 12';

/** One entry per nav link, in the order app.md lists them. */
export const NAV_LINKS: { href: string; label: string }[] = [
  { href: '/', label: 'Home' },
  { href: '/todos', label: 'Todos' },
  { href: '/catalog', label: 'Catalog' },
  { href: '/login', label: 'Sign in' },
  { href: '/dashboard', label: 'Dashboard' },
  { href: '/whats-new', label: "What's new" },
];

/** The five lessons, as the home page lists them. */
export const LESSONS: { href: string; title: string; summary: string }[] = [
  { href: '/todos', title: 'Todos', summary: 'Client state with useState and the pure todo functions.' },
  { href: '/catalog', title: 'Catalog', summary: 'getServerSideProps loads products on the server; filtering and the cart run in the browser.' },
  { href: '/login', title: 'Sign in', summary: 'An API route checks the password and sets a signed httpOnly cookie.' },
  { href: '/dashboard', title: 'Dashboard', summary: 'Middleware plus a signature check in getServerSideProps protect the page.' },
  { href: '/whats-new', title: "What's new", summary: 'Middleware, React 18, next/future/image, on-demand ISR and SWC.' },
];
