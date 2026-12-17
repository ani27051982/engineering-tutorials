/**
 * Cookie options for the session (server only).
 *
 * Server Actions set cookies with `(await cookies()).set(name, value, options)`;
 * Next.js serialises the Set-Cookie header for you.
 *
 * @author Animesh Kumar Dubey
 */
import { SESSION_MAX_AGE_SECONDS } from './constants';

/** The shape `cookies.set()` accepts for the options we use. */
export interface SessionCookieOptions {
  httpOnly: true;
  sameSite: 'lax';
  path: '/';
  maxAge: number;
  secure: boolean;
}

/**
 * HttpOnly hides the cookie from page scripts; SameSite=Lax stops other sites
 * from sending it on cross-site POSTs. `Secure` is opt-in
 * (SESSION_COOKIE_SECURE=true) because the tutorial runs on http://localhost.
 */
export function sessionCookieOptions(maxAge: number = SESSION_MAX_AGE_SECONDS): SessionCookieOptions {
  return { httpOnly: true, sameSite: 'lax', path: '/', maxAge, secure: process.env.SESSION_COOKIE_SECURE === 'true' };
}
