'use server';

/**
 * Server Actions for signing in and out.
 *
 * 'use server' at the top of the file makes every exported async function
 * an action: the browser never gets this code, only an id it can POST to.
 * A <form action={...}> works before (or without) JavaScript, as a plain
 * form post. Actions are public endpoints, so they validate their input.
 *
 * @author Animesh Kumar Dubey
 */
import { cookies } from 'next/headers';
import { redirect } from 'next/navigation';
import { after } from 'next/server';
import { DEMO_ACCOUNTS, LoginErrors, authenticate, hasErrors, validateLogin } from '@/logic/auth';
import { recordEvent } from '@/whats-new/server-log';
import { sessionCookieOptions } from './cookie';
import { AFTER_LOGIN_PATH, LOGIN_PATH, SESSION_COOKIE } from './constants';
import { createSessionToken } from './session';

/** What signIn hands back to the form through useActionState. */
export interface SignInState {
  /** The email to put back in the field: React 19 resets a form after its action. */
  email: string;
  /** Form-level failure, shown in role="alert". */
  error: string | null;
  /** Field errors found on the server (only reachable when JavaScript is off). */
  fieldErrors: LoginErrors | null;
}

/**
 * Checks the credentials and, on success, sets the session cookie and
 * redirects to the dashboard. `cookies()` is async in Next.js 15.
 */
export async function signIn(_previous: SignInState, formData: FormData): Promise<SignInState> {
  const email = String(formData.get('email') ?? '');
  const password = String(formData.get('password') ?? '');

  const fieldErrors = validateLogin({ email, password });
  if (hasErrors(fieldErrors)) return { email, error: null, fieldErrors };

  const user = authenticate(DEMO_ACCOUNTS, email, password);
  if (!user) return { email, error: 'Invalid email or password', fieldErrors: null };

  const cookieStore = await cookies();
  cookieStore.set(SESSION_COOKIE, createSessionToken(user), sessionCookieOptions());
  // after() (stable in 15.1) runs once the response has been sent: logging
  // and analytics no longer delay the redirect the user is waiting for.
  after(() => recordEvent('sign-in'));
  redirect(AFTER_LOGIN_PATH);
}

/** Expires the session cookie and goes back to the sign-in page. */
export async function signOut(): Promise<void> {
  const cookieStore = await cookies();
  cookieStore.set(SESSION_COOKIE, '', sessionCookieOptions(0));
  redirect(LOGIN_PATH);
}
