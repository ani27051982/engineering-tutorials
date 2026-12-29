/**
 * The middleware's decision, as a pure function so it is easy to test.
 *
 * It only checks that the session cookie is present. session.ts signs with
 * Node's crypto module, which the Edge runtime does not have. Middleware could
 * verify the HMAC with Web Crypto (`crypto.subtle`) instead, but it is a first,
 * cheap filter, not the security boundary. The dashboard Server Component verifies the
 * signature again (with cookies() and redirect()) before it reads any data.
 *
 * @author Animesh Kumar Dubey
 */
import { LOGIN_PATH } from './constants';

/** Returns the path to redirect to, or null to let the request through. */
export function guardRedirect(pathname: string, hasSessionCookie: boolean): string | null {
  const protectedPath = pathname === '/dashboard' || pathname.startsWith('/dashboard/');
  return protectedPath && !hasSessionCookie ? LOGIN_PATH : null;
}
