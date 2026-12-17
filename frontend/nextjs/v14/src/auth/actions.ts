'use server';

/**
 * Server Actions for signing in and out (stable in Next.js 14).
 *
 * 'use server' at the top of the file makes every exported async function
 * an action: the browser never gets this code, only an id it can POST to.
 * A <form action={signIn}> works before (or without) JavaScript, as a plain
 * form post, and with JavaScript it becomes a fetch handled by the router.
 * Actions are public endpoints, so they validate their input like an API would.
 *
 * @author Animesh Kumar Dubey
 */
import { cookies } from 'next/headers';
import { redirect } from 'next/navigation';
import { DEMO_ACCOUNTS, LoginErrors, authenticate, hasErrors, validateLogin } from '@/logic/auth';
import { sessionCookieOptions } from './cookie';
import { AFTER_LOGIN_PATH, LOGIN_PATH, SESSION_COOKIE } from './constants';
import { createSessionToken } from './session';

/** What signIn hands back to the form through useFormState. */
export interface SignInState {
  /** Form-level failure, shown in role="alert". */
  error: string | null;
  /** Field errors found on the server (only reachable when JavaScript is off). */
  fieldErrors: LoginErrors | null;
}

/**
 * Checks the credentials and, on success, sets the session cookie and
 * redirects to the dashboard. Setting a cookie in an action also clears the
 * client router cache, so no page rendered while signed out is reused.
 */
export async function signIn(_previous: SignInState, formData: FormData): Promise<SignInState> {
  const email = String(formData.get('email') ?? '');
  const password = String(formData.get('password') ?? '');

  const fieldErrors = validateLogin({ email, password });
  if (hasErrors(fieldErrors)) return { error: null, fieldErrors };

  const user = authenticate(DEMO_ACCOUNTS, email, password);
  if (!user) return { error: 'Invalid email or password', fieldErrors: null };

  cookies().set(SESSION_COOKIE, createSessionToken(user), sessionCookieOptions());
  redirect(AFTER_LOGIN_PATH); // throws: the router follows it, or the browser gets a 303
}

/** Expires the session cookie and goes back to the sign-in page. */
export async function signOut(): Promise<void> {
  cookies().set(SESSION_COOKIE, '', sessionCookieOptions(0));
  redirect(LOGIN_PATH);
}
