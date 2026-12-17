/**
 * Nested catalog layout that keeps the Catalog heading on screen while loading
 * and error states swap the content.
 *
 * @author Animesh Kumar Dubey
 */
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
