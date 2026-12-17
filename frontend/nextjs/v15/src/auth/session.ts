/**
 * Signed session tokens (server only).
 *
 * A token is `base64url(JSON payload) + "." + base64url(HMAC-SHA256)`. The
 * payload is readable by anyone who has the cookie, so it holds nothing
 * secret; the signature means nobody can change it (or invent one) without
 * the server's secret. It is a tiny, dependency-free cousin of a JWT.
 *
 * @author Animesh Kumar Dubey
 */
import 'server-only';
import { Buffer } from 'buffer';
import { createHmac, timingSafeEqual } from 'crypto';
import type { User } from '@/logic/auth';
import { SESSION_MAX_AGE_SECONDS } from './constants';

interface SessionPayload extends User {
  /** Expiry as Unix time in seconds. */
  exp: number;
}

/** Fallback for local runs only. Set SESSION_SECRET in every real deployment. */
const DEV_SECRET = 'dev-only-secret-change-me';

/** The HMAC key: SESSION_SECRET from the environment, or the dev default. */
export function sessionSecret(): string {
  return process.env.SESSION_SECRET || DEV_SECRET;
}

function sign(data: string, secret: string): string {
  return createHmac('sha256', secret).update(data).digest('base64url');
}

/** Creates a token for `user` that expires SESSION_MAX_AGE_SECONDS after `now`. */
export function createSessionToken(user: User, now: number = Date.now(), secret: string = sessionSecret()): string {
  const payload: SessionPayload = {
    email: user.email,
    name: user.name,
    exp: Math.floor(now / 1000) + SESSION_MAX_AGE_SECONDS,
  };
  const body = Buffer.from(JSON.stringify(payload)).toString('base64url');
  return `${body}.${sign(body, secret)}`;
}

/**
 * Returns the user in a valid token, or null when the token is missing,
 * malformed, signed with another secret, or expired.
 */
export function readSessionToken(
  token: string | undefined | null,
  now: number = Date.now(),
  secret: string = sessionSecret(),
): User | null {
  if (!token) return null;
  const [body, signature, extra] = token.split('.');
  if (!body || !signature || extra !== undefined) return null;

  // Compare in constant time so the response time does not leak how many
  // leading characters of a forged signature were right.
  const expected = Buffer.from(sign(body, secret));
  const actual = Buffer.from(signature);
  if (expected.length !== actual.length || !timingSafeEqual(expected, actual)) return null;

  try {
    const payload = JSON.parse(Buffer.from(body, 'base64url').toString('utf8')) as SessionPayload;
    if (typeof payload.exp !== 'number' || payload.exp * 1000 <= now) return null;
    if (typeof payload.email !== 'string' || typeof payload.name !== 'string') return null;
    return { email: payload.email, name: payload.name };
  } catch {
    return null;
  }
}
