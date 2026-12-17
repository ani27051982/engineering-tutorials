/**
 * Pages Router API route that accepts POST requests and expires the httpOnly
 * session cookie.
 *
 * @author Animesh Kumar Dubey
 */
import type { NextApiRequest, NextApiResponse } from 'next';
import { clearedSessionCookie } from '@/auth/cookie';

/** POST /api/logout: expires the session cookie. Only the server can, because it is httpOnly. */
export default function logoutHandler(req: NextApiRequest, res: NextApiResponse) {
  if (req.method !== 'POST') {
    res.setHeader('Allow', 'POST');
    return res.status(405).json({ error: 'Method not allowed' });
  }
  res.setHeader('Set-Cookie', clearedSessionCookie());
  return res.status(204).end();
}
