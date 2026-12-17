/**
 * A stand-in for the Pages Router instance. The real `next/link` and
 * `useRouter()` read the router from RouterContext, so providing this object
 * lets components run unchanged in jsdom while the test sees every push().
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { RouterContext } from 'next/dist/shared/lib/router-context';
import mitt from 'next/dist/shared/lib/mitt';
import type { NextRouter } from 'next/router';

export function createMockRouter(pathname = '/'): NextRouter {
  return {
    pathname,
    route: pathname,
    asPath: pathname,
    basePath: '',
    query: {},
    isLocaleDomain: false,
    isFallback: false,
    isReady: true,
    isPreview: false,
    push: jest.fn(async () => true),
    replace: jest.fn(async () => true),
    reload: jest.fn(),
    back: jest.fn(),
    prefetch: jest.fn(async () => undefined),
    beforePopState: jest.fn(),
    events: mitt(),
  };
}

export function RouterProvider({ router, children }: { router: NextRouter; children: ReactNode }) {
  return <RouterContext.Provider value={router}>{children}</RouterContext.Provider>;
}
