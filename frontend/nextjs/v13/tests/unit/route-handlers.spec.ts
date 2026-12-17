/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import { POST as login } from '@/app/api/login/route';
import { POST as logout } from '@/app/api/logout/route';
import { GET as staticTime } from '@/app/api/whats-new/static-time/route';
import * as dynamicTimeRoute from '@/app/api/whats-new/dynamic-time/route';
import { readSessionToken } from '@/auth/session';

function loginRequest(body: unknown) {
  return new Request('http://localhost/api/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
}

describe('POST /api/login', () => {
  it('rejects malformed input with 400', async () => {
    expect((await login(loginRequest('not json'))).status).toBe(400);
    expect((await login(loginRequest({ email: 'demo@example.com' }))).status).toBe(400);
    expect((await login(loginRequest({ email: 'nope', password: 'Passw0rd!' }))).status).toBe(400);
  });

  it('rejects wrong credentials with 401 and no cookie', async () => {
    const response = await login(loginRequest({ email: 'demo@example.com', password: 'WrongPass1' }));
    expect(response.status).toBe(401);
    expect(await response.json()).toEqual({ error: 'Invalid email or password' });
    expect(response.cookies.get('tutorial_session')).toBeUndefined();
  });

  it('signs in (email trimmed, any case) and sets a signed httpOnly cookie', async () => {
    const response = await login(loginRequest({ email: '  DEMO@example.com ', password: 'Passw0rd!' }));
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ user: { email: 'demo@example.com', name: 'Demo User' } });
    const cookie = response.cookies.get('tutorial_session');
    expect(cookie).toEqual(expect.objectContaining({ httpOnly: true, path: '/', sameSite: 'lax', maxAge: 28800 }));
    expect(readSessionToken(cookie?.value)).toEqual({ email: 'demo@example.com', name: 'Demo User' });
  });
});

describe('POST /api/logout', () => {
  it('expires the cookie on path /', () => {
    const response = logout();
    expect(response.status).toBe(204);
    expect(response.headers.get('set-cookie')).toMatch(/^tutorial_session=; Path=\/; Max-Age=0/);
  });
});

describe("What's new route handlers", () => {
  it('both answer with the current time when called directly', async () => {
    const before = Date.now();
    const body = (await staticTime().json()) as { time: string };
    expect(Date.parse(body.time)).toBeGreaterThanOrEqual(before);
    expect(await dynamicTimeRoute.GET().json()).toEqual({ time: expect.any(String) });
  });

  it('only the dynamic one opts out of the static default', () => {
    expect(dynamicTimeRoute.dynamic).toBe('force-dynamic');
  });
});
