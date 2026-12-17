/**
 * A stand-in App Router instance. The real `next/link` reads the router from
 * AppRouterContext, so providing this object lets Links run unchanged in
 * jsdom while the test sees every push().
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { AppRouterContext, type AppRouterInstance } from 'next/dist/shared/lib/app-router-context.shared-runtime';

export function createMockAppRouter(): AppRouterInstance {
  return {
    back: jest.fn(),
    forward: jest.fn(),
    refresh: jest.fn(),
    push: jest.fn(),
    replace: jest.fn(),
    prefetch: jest.fn(),
  };
}

export function AppRouterProvider({ router, children }: { router: AppRouterInstance; children: ReactNode }) {
  return <AppRouterContext.Provider value={router}>{children}</AppRouterContext.Provider>;
}
