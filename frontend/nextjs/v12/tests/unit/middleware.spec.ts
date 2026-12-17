/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
// Node 16 has no global Request/Response; `next start` installs this polyfill too.
import 'next/dist/server/node-polyfill-fetch';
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

  it('adds x-handled-by to the demo API route', () => {
    expect(middleware(request('/api/middleware-demo')).headers.get('x-handled-by')).toBe('middleware');
  });

  it('only matches the dashboard and the demo route', () => {
    expect(config.matcher).toEqual(['/dashboard/:path*', '/api/middleware-demo']);
  });
});
