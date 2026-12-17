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
 * Reads and verifies the session cookie of the current request.
 *
 * Next.js 15 made the request APIs asynchronous: `cookies()`, `headers()`,
 * `draftMode()`, and a page's `params` and `searchParams` are Promises. That
 * lets Next.js start rendering the parts of a page that do not depend on the
 * request before the request data is needed.
 */
export async function currentUser(): Promise<User | null> {
  const cookieStore = await cookies();
  return readSessionToken(cookieStore.get(SESSION_COOKIE)?.value);
}
