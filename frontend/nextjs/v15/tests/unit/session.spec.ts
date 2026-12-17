/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import { createSessionToken, readSessionToken } from '@/auth/session';
import { SESSION_MAX_AGE_SECONDS } from '@/auth/constants';

const user = { email: 'demo@example.com', name: 'Demo User' };
const now = Date.UTC(2026, 0, 1);

describe('session tokens', () => {
  it('round-trips the user', () => {
    const token = createSessionToken(user, now, 'secret');
    expect(readSessionToken(token, now + 1000, 'secret')).toEqual(user);
  });

  it('rejects a token whose payload was edited', () => {
    const token = createSessionToken(user, now, 'secret');
    const [, signature] = token.split('.');
    const forged = Buffer.from(JSON.stringify({ ...user, name: 'Admin', exp: 9999999999 })).toString('base64url');
    expect(readSessionToken(`${forged}.${signature}`, now, 'secret')).toBeNull();
  });

  it('rejects a token signed with another secret', () => {
    expect(readSessionToken(createSessionToken(user, now, 'other'), now, 'secret')).toBeNull();
  });

  it('expires after SESSION_MAX_AGE_SECONDS', () => {
    const token = createSessionToken(user, now, 'secret');
    expect(readSessionToken(token, now + (SESSION_MAX_AGE_SECONDS - 1) * 1000, 'secret')).toEqual(user);
    expect(readSessionToken(token, now + SESSION_MAX_AGE_SECONDS * 1000, 'secret')).toBeNull();
  });

  it.each([undefined, null, '', 'abc', 'a.b.c', '.sig', 'body.'])('rejects malformed token %p', (token) => {
    expect(readSessionToken(token, now, 'secret')).toBeNull();
  });

  it('uses SESSION_SECRET from the environment', () => {
    const previous = process.env.SESSION_SECRET;
    process.env.SESSION_SECRET = 'from-env';
    try {
      const token = createSessionToken(user, now);
      expect(readSessionToken(token, now, 'from-env')).toEqual(user);
      expect(readSessionToken(token, now, 'dev-only-secret-change-me')).toBeNull();
    } finally {
      process.env.SESSION_SECRET = previous;
    }
  });
});
