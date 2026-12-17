/**
 * instrumentation.ts (stable in Next.js 15). Next.js calls register() once
 * when a server instance starts, before it handles any request: the place to
 * set up tracing (OpenTelemetry), metrics or, here, to note the start time.
 * With the src/ layout the file lives in src/.
 *
 * @author Animesh Kumar Dubey
 */
import type { Instrumentation } from 'next';
import { markServerStarted } from '@/server/started';

/** Runs once per server runtime (nodejs, and edge for middleware). */
export function register(): void {
  if (process.env.NEXT_RUNTIME === 'nodejs') markServerStarted();
}

/**
 * New in 15: called for every error thrown while rendering, in a route
 * handler, a Server Action or middleware, with the request and route
 * context. A real app would forward it to its error tracker.
 */
export const onRequestError: Instrumentation.onRequestError = (error, request, context) => {
  const message = error instanceof Error ? error.message : String(error);
  console.error(`[onRequestError] ${request.method} ${request.path} (${context.routeType}): ${message}`);
};
