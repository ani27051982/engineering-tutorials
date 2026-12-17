/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import { sessionCookieOptions } from '@/auth/cookie';
import { guardRedirect } from '@/auth/guard';

describe('session cookie options', () => {
  afterEach(() => {
    delete process.env.SESSION_COOKIE_SECURE;
  });

  it('are httpOnly, SameSite=Lax, site-wide and last eight hours', () => {
    expect(sessionCookieOptions()).toEqual({ httpOnly: true, sameSite: 'lax', path: '/', maxAge: 28800, secure: false });
  });

  it('expire immediately with maxAge 0 (sign out)', () => {
    expect(sessionCookieOptions(0).maxAge).toBe(0);
  });

  it('are Secure when SESSION_COOKIE_SECURE=true', () => {
    process.env.SESSION_COOKIE_SECURE = 'true';
    expect(sessionCookieOptions().secure).toBe(true);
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
