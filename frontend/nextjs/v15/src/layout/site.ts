/**
 * What the pages call this app; must match e2e.json.
 *
 * @author Animesh Kumar Dubey
 */
export const FRAMEWORK_TITLE = 'Next.js 15';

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
  { href: '/todos', title: 'Todos', summary: "A 'use client' component inside a Server Component page." },
  { href: '/catalog', title: 'Catalog', summary: 'An async Server Component reads the products and awaits searchParams; next/form makes the filters a link.' },
  { href: '/login', title: 'Sign in', summary: 'useActionState drives a Server Action that sets a signed httpOnly cookie (await cookies()).' },
  { href: '/dashboard', title: 'Dashboard', summary: 'cookies() and redirect() guard a Server Component; signing out is a Server Action form.' },
  { href: '/whats-new', title: "What's new", summary: 'React 19, async request APIs, next/form, uncached GET handlers, after() and instrumentation.' },
];
