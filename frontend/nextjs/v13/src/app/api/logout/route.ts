/**
 * App Router route handler that expires the httpOnly session cookie on POST
 * with a 204 response.
 *
 * @author Animesh Kumar Dubey
 */
import { NextResponse } from 'next/server';
import { sessionCookieOptions } from '@/auth/cookie';
import { SESSION_COOKIE } from '@/auth/constants';

/**
 * POST /api/logout: expires the session cookie (only the server can, it is
 * httpOnly). Same path as when it was set, or the browser keeps the old one.
 */
export function POST() {
  const response = new NextResponse(null, { status: 204 });
  response.cookies.set(SESSION_COOKIE, '', sessionCookieOptions(0));
  return response;
}
