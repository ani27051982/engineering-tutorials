/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import { clearedSessionCookie, sessionCookie } from '@/auth/cookie';
import { guardRedirect } from '@/auth/guard';

describe('session cookie header', () => {
  afterEach(() => {
    delete process.env.SESSION_COOKIE_SECURE;
  });

  it('is httpOnly, SameSite=Lax and lasts eight hours', () => {
    expect(sessionCookie('tok')).toBe('tutorial_session=tok; Path=/; HttpOnly; SameSite=Lax; Max-Age=28800');
  });

  it('clearing sets Max-Age=0', () => {
    expect(clearedSessionCookie()).toContain('tutorial_session=;');
    expect(clearedSessionCookie()).toContain('Max-Age=0');
  });

  it('adds Secure when SESSION_COOKIE_SECURE=true', () => {
    process.env.SESSION_COOKIE_SECURE = 'true';
    expect(sessionCookie('tok')).toMatch(/; Secure$/);
  });
});

describe('guardRedirect', () => {
  it('sends signed-out visitors of the dashboard to /login', () => {
    expect(guardRedirect('/dashboard', false)).toBe('/login');
    expect(guardRedirect('/dashboard/orders', false)).toBe('/login');
  });

  it('lets a request with a cookie through (the page verifies it)', () => {
    expect(guardRedirect('/dashboard', true)).toBeNull();
  });

  it('ignores other paths', () => {
    expect(guardRedirect('/catalog', false)).toBeNull();
    expect(guardRedirect('/dashboards', false)).toBeNull();
  });
});
