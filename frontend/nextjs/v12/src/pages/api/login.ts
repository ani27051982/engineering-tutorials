/**
 * Pages Router API route that validates a POSTed email and password,
 * authenticates against demo accounts and sets the session cookie.
 *
 * @author Animesh Kumar Dubey
 */
import type { NextApiRequest, NextApiResponse } from 'next';
import { DEMO_ACCOUNTS, User, authenticate, hasErrors, validateLogin } from '@/logic/auth';
import { sessionCookie } from '@/auth/cookie';
import { createSessionToken } from '@/auth/session';

type LoginResponse = { user: User } | { error: string };

/**
 * POST /api/login with JSON `{ email, password }`.
 * 200 + Set-Cookie on success, 401 for wrong credentials, 400 for bad input,
 * 405 for other methods. The browser already validated the fields, but the
 * server validates again: anyone can call an API route directly.
 */
export default function loginHandler(req: NextApiRequest, res: NextApiResponse<LoginResponse>) {
  if (req.method !== 'POST') {
    res.setHeader('Allow', 'POST');
    return res.status(405).json({ error: 'Method not allowed' });
  }
  const { email, password } = (req.body ?? {}) as { email?: unknown; password?: unknown };
  if (typeof email !== 'string' || typeof password !== 'string' || hasErrors(validateLogin({ email, password }))) {
    return res.status(400).json({ error: 'Enter a valid email and password' });
  }
  const user = authenticate(DEMO_ACCOUNTS, email, password);
  if (!user) return res.status(401).json({ error: 'Invalid email or password' });

  res.setHeader('Set-Cookie', sessionCookie(createSessionToken(user)));
  return res.status(200).json({ user });
}
