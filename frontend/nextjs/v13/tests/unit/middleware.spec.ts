/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import { NextRequest } from 'next/server';
import { config, middleware } from '@/middleware';

function request(path: string, cookie?: string) {
  return new NextRequest(`http://localhost${path}`, { headers: cookie ? { cookie } : {} });
}

describe('middleware', () => {
  it('redirects /dashboard to /login without a session cookie', () => {
    const response = middleware(request('/dashboard'));
    expect(response.status).toBe(307);
    expect(response.headers.get('location')).toBe('http://localhost/login');
  });

  it('lets /dashboard through when the cookie is present', () => {
    const response = middleware(request('/dashboard', 'tutorial_session=anything'));
    expect(response.headers.get('x-middleware-next')).toBe('1');
  });

  it('ignores other cookies', () => {
    expect(middleware(request('/dashboard', 'theme=dark')).status).toBe(307);
  });

  it('only matches the dashboard', () => {
    expect(config.matcher).toEqual(['/dashboard/:path*']);
  });
});
