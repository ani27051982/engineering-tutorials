/**
 * App Router route handler that validates a POSTed email and password,
 * authenticates against demo accounts and sets the session cookie.
 *
 * @author Animesh Kumar Dubey
 */
import { NextResponse } from 'next/server';
import { DEMO_ACCOUNTS, authenticate, hasErrors, validateLogin } from '@/logic/auth';
import { sessionCookieOptions } from '@/auth/cookie';
import { SESSION_COOKIE } from '@/auth/constants';
import { createSessionToken } from '@/auth/session';

/**
 * POST /api/login with JSON `{ email, password }`: a route handler (13.2),
 * the App Router's replacement for pages/api. It takes a Web `Request` and
 * returns a `Response`. 200 + Set-Cookie on success, 401 for wrong
 * credentials, 400 for bad input. Other methods get 405 automatically.
 */
export async function POST(request: Request) {
  const body = (await request.json().catch(() => null)) as { email?: unknown; password?: unknown } | null;
  const email = body?.email;
  const password = body?.password;
  // The browser validated already, but anyone can call this URL directly.
  if (typeof email !== 'string' || typeof password !== 'string' || hasErrors(validateLogin({ email, password }))) {
    return NextResponse.json({ error: 'Enter a valid email and password' }, { status: 400 });
  }
  const user = authenticate(DEMO_ACCOUNTS, email, password);
  if (!user) return NextResponse.json({ error: 'Invalid email or password' }, { status: 401 });

  const response = NextResponse.json({ user });
  response.cookies.set(SESSION_COOKIE, createSessionToken(user), sessionCookieOptions());
  return response;
}
