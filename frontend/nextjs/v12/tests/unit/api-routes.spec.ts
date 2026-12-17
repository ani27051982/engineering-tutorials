/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import loginHandler from '@/pages/api/login';
import logoutHandler from '@/pages/api/logout';
import middlewareDemoHandler from '@/pages/api/middleware-demo';
import revalidateHandler from '@/pages/api/revalidate';
import { readSessionToken } from '@/auth/session';
import { callApi, cookieFrom } from '../helpers/api';

describe('POST /api/login', () => {
  it('only accepts POST', async () => {
    const result = await callApi(loginHandler, { method: 'GET' });
    expect(result.status).toBe(405);
    expect(result.headers.allow).toBe('POST');
  });

  it('rejects malformed input with 400', async () => {
    expect((await callApi(loginHandler, { method: 'POST', body: {} })).status).toBe(400);
    expect((await callApi(loginHandler, { method: 'POST', body: { email: 'x', password: 'Passw0rd!' } })).status).toBe(400);
  });

  it('rejects wrong credentials with 401 and no cookie', async () => {
    const result = await callApi(loginHandler, { method: 'POST', body: { email: 'demo@example.com', password: 'WrongPass1' } });
    expect(result.status).toBe(401);
    expect(result.body).toEqual({ error: 'Invalid email or password' });
    expect(result.headers['set-cookie']).toBeUndefined();
  });

  it('signs in (email trimmed, any case) and sets a signed session cookie', async () => {
    const result = await callApi(loginHandler, { method: 'POST', body: { email: '  DEMO@example.com ', password: 'Passw0rd!' } });
    expect(result.status).toBe(200);
    expect(result.body).toEqual({ user: { email: 'demo@example.com', name: 'Demo User' } });
    expect(result.headers['set-cookie']).toContain('HttpOnly');
    const token = cookieFrom(result.headers['set-cookie']).tutorial_session;
    expect(readSessionToken(token)).toEqual({ email: 'demo@example.com', name: 'Demo User' });
  });
});

describe('POST /api/logout', () => {
  it('expires the cookie', async () => {
    const result = await callApi(logoutHandler, { method: 'POST' });
    expect(result.status).toBe(204);
    expect(result.headers['set-cookie']).toContain('Max-Age=0');
  });

  it('only accepts POST', async () => {
    expect((await callApi(logoutHandler, { method: 'GET' })).status).toBe(405);
  });
});

describe("What's new API routes", () => {
  it('middleware-demo answers with a message', async () => {
    expect((await callApi(middlewareDemoHandler)).body).toEqual({ message: 'Hello from an API route' });
  });

  it('revalidate calls res.revalidate on POST only', async () => {
    const result = await callApi(revalidateHandler, { method: 'POST' });
    expect(result.body).toEqual({ revalidated: true });
    expect(result.headers['x-revalidated']).toBe('yes');
    expect((await callApi(revalidateHandler, { method: 'GET' })).status).toBe(405);
  });
});
