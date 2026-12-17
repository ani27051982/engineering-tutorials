/**
 * Who is signed in, for Server Components and Server Actions.
 *
 * @author Animesh Kumar Dubey
 */
import 'server-only';
import { cookies } from 'next/headers';
import type { User } from '@/logic/auth';
import { SESSION_COOKIE } from './constants';
import { readSessionToken } from './session';

/**
 * Reads and verifies the session cookie of the current request. `cookies()`
 * is a "dynamic function": calling it opts the page into rendering per
 * request, which is exactly right for a page that differs per user.
 */
export function currentUser(): User | null {
  return readSessionToken(cookies().get(SESSION_COOKIE)?.value);
}
