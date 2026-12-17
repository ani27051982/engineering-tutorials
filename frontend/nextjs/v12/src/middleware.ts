/**
 * Middleware (stable since Next.js 12.2) runs before a request reaches a page
 * or API route, in the lightweight Edge runtime.
 *
 * Two jobs here:
 * 1. Send signed-out visitors of /dashboard to /login before any rendering
 *    happens (a cheap presence check; the page verifies the signature).
 * 2. The What's new demo: tag responses of /api/middleware-demo with a header,
 *    so the page can show that middleware ran.
 *
 * @author Animesh Kumar Dubey
 */
import { NextResponse } from 'next/server';
import type { NextRequest } from 'next/server';
import { SESSION_COOKIE } from './auth/constants';
import { guardRedirect } from './auth/guard';

/** Runs for every path in `config.matcher`. */
export function middleware(request: NextRequest) {
  const { pathname } = request.nextUrl;

  if (pathname === '/api/middleware-demo') {
    const response = NextResponse.next();
    response.headers.set('x-handled-by', 'middleware');
    return response;
  }

  // In Next.js 12 `cookies.get()` returns the value string (13 returns an object).
  const target = guardRedirect(pathname, Boolean(request.cookies.get(SESSION_COOKIE)));
  if (target) return NextResponse.redirect(new URL(target, request.url));
  return NextResponse.next();
}

/** Only these paths run the middleware; everything else skips it entirely. */
export const config = {
  matcher: ['/dashboard/:path*', '/api/middleware-demo'],
};
