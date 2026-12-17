/**
 * @jest-environment node
 *
 * The sign-in Server Actions, called as the plain async functions they are.
 * cookies() is backed by a test cookie jar; redirect() throws its usual
 * NEXT_REDIRECT error, which is how Next.js learns where to go.
 *
 * @author Animesh Kumar Dubey
 */
import { getURLFromRedirectError, isRedirectError } from 'next/dist/client/components/redirect';
import { signIn, signOut } from '@/auth/actions';
import { readSessionToken } from '@/auth/session';
import { createCookieJar } from '../helpers/cookie-jar';

const jar = createCookieJar();
jest.mock('next/headers', () => ({ cookies: () => jar }));

const EMPTY = { error: null, fieldErrors: null };

function form(email: string, password: string) {
  const data = new FormData();
  data.set('email', email);
  data.set('password', password);
  return data;
}

async function redirectOf(promise: Promise<unknown>): Promise<string> {
  try {
    await promise;
  } catch (error) {
    if (isRedirectError(error)) return getURLFromRedirectError(error);
    throw error;
  }
  throw new Error('expected a redirect');
}

beforeEach(() => {
  jar.values = {};
});

describe('signIn', () => {
  it('returns field errors for invalid input (what a no-JavaScript submit shows)', async () => {
    expect(await signIn(EMPTY, form('not-an-email', 'short'))).toEqual({
      error: null,
      fieldErrors: { email: 'Enter a valid email', password: 'Password must be at least 8 characters' },
    });
  });

  it('returns the form error for wrong credentials and sets no cookie', async () => {
    expect(await signIn(EMPTY, form('demo@example.com', 'WrongPass1'))).toEqual({
      error: 'Invalid email or password',
      fieldErrors: null,
    });
    expect(jar.values).toEqual({});
  });

  it('sets a signed httpOnly cookie and redirects to the dashboard', async () => {
    expect(await redirectOf(signIn(EMPTY, form('  DEMO@example.com ', 'Passw0rd!')))).toBe('/dashboard');
    expect(readSessionToken(jar.values.tutorial_session)).toEqual({ email: 'demo@example.com', name: 'Demo User' });
    expect(jar.options.tutorial_session).toEqual(expect.objectContaining({ httpOnly: true, sameSite: 'lax', path: '/' }));
  });
});

describe('signOut', () => {
  it('expires the cookie and redirects to /login', async () => {
    jar.values.tutorial_session = 'token';
    expect(await redirectOf(signOut())).toBe('/login');
    expect(jar.values).toEqual({});
    expect(jar.options.tutorial_session).toEqual(expect.objectContaining({ maxAge: 0, path: '/' }));
  });
});
