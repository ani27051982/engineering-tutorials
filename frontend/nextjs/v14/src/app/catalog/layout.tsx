import type { ReactNode } from 'react';

/**
 * A nested layout: the heading stays on screen while loading.tsx and
 * error.tsx swap the content below it.
 */
export default function CatalogLayout({ children }: { children: ReactNode }) {
  return (
    <>
      <h1>Catalog</h1>
      {children}
    </>
  );
}
