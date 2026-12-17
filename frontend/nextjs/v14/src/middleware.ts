/**
 * Middleware runs before a request reaches a page or route handler, in the
 * lightweight Edge runtime. It sends signed-out visitors of /dashboard to
 * /login before any rendering happens: a cheap presence check, because the
 * dashboard page verifies the signature itself (see auth/README.md).
 *
 * @author Animesh Kumar Dubey
 */
import { NextResponse } from 'next/server';
import type { NextRequest } from 'next/server';
import { SESSION_COOKIE } from './auth/constants';
import { guardRedirect } from './auth/guard';

/** Runs for every path in `config.matcher`. */
export function middleware(request: NextRequest) {
  // Next.js 13 changed request.cookies: get() now returns { name, value }; has() checks presence.
  const target = guardRedirect(request.nextUrl.pathname, request.cookies.has(SESSION_COOKIE));
  if (target) return NextResponse.redirect(new URL(target, request.url));
  return NextResponse.next();
}

/** Only the dashboard runs the middleware; everything else skips it entirely. */
export const config = {
  matcher: ['/dashboard/:path*'],
};
