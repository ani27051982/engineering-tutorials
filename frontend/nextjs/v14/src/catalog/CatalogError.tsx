/**
 * Client error boundary for the catalogue that shows a load failure alert and a
 * Try again button refreshing the router.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useRouter } from 'next/navigation';
import { useTransition } from 'react';

/**
 * The catalogue's error boundary (app/catalog/error.tsx re-exports it).
 * Error boundaries must be Client Components. `reset()` alone would only
 * re-render the boundary; refreshing the router first asks the server to run
 * the Server Component again.
 */
export function CatalogError({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  const router = useRouter();
  const [pending, startTransition] = useTransition();
  return (
    <>
      <p role="alert">Could not load products</p>
      <button
        type="button"
        disabled={pending}
        onClick={() =>
          startTransition(() => {
            router.refresh();
            reset();
          })
        }
      >
        Try again
      </button>
    </>
  );
}
