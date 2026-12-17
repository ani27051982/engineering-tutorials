/**
 * Async Server Component that loads products on the server and passes them to
 * the client catalogue view.
 *
 * @author Animesh Kumar Dubey
 */
import { loadProducts } from '@/server/data';
import { CatalogView } from './CatalogView';

/**
 * An async Server Component: it awaits the data right in the component, on
 * the server, and passes the result to a Client Component. No
 * getServerSideProps, no API route, no client-side fetch. If loadProducts
 * throws, the nearest error.tsx renders instead; while it runs, loading.tsx
 * is streamed to the browser.
 */
export async function CatalogPage() {
  const products = await loadProducts();
  return <CatalogView products={products} />;
}
