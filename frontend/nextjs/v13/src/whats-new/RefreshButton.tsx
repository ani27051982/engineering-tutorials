/**
 * Client button that calls router.refresh in a transition to re-render the
 * route's Server Components while keeping client state.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useRouter } from 'next/navigation';
import { useTransition } from 'react';

/**
 * router.refresh() re-runs the Server Components of the current route and
 * merges the result in, keeping client state (the counter keeps its count).
 */
export function RefreshButton() {
  const router = useRouter();
  const [pending, startTransition] = useTransition();
  return (
    <button type="button" disabled={pending} onClick={() => startTransition(() => router.refresh())}>
      {pending ? 'Refreshing…' : 'Render the server parts again'}
    </button>
  );
}
