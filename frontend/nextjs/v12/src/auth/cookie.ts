/**
 * Set-Cookie headers for the session (server only).
 *
 * Pages Router API routes get a plain Node.js response object, so the cookie
 * header is written by hand here. (The App Router in Next.js 13+ gives you
 * `cookies().set()` instead.)
 *
 * @author Animesh Kumar Dubey
 */
import { SESSION_COOKIE, SESSION_MAX_AGE_SECONDS } from './constants';

/**
 * `Secure` keeps the cookie off plain HTTP. The tutorial runs on
 * http://localhost, so it is opt-in: set SESSION_COOKIE_SECURE=true behind HTTPS.
 */
function secureFlag(): string {
  return process.env.SESSION_COOKIE_SECURE === 'true' ? '; Secure' : '';
}

/**
 * The cookie that stores a session token. HttpOnly hides it from page
 * scripts (an XSS bug cannot read it); SameSite=Lax stops other sites from
 * sending it on cross-site POSTs.
 */
export function sessionCookie(token: string): string {
  return `${SESSION_COOKIE}=${token}; Path=/; HttpOnly; SameSite=Lax; Max-Age=${SESSION_MAX_AGE_SECONDS}${secureFlag()}`;
}

/** A cookie that replaces the session with an empty, already expired one. */
export function clearedSessionCookie(): string {
  return `${SESSION_COOKIE}=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0${secureFlag()}`;
}
