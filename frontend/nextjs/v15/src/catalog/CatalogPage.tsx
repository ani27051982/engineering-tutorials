/**
 * Async Server Component that loads products and awaits searchParams to pass
 * products and the URL-derived query to the catalogue view.
 *
 * @author Animesh Kumar Dubey
 */
import { loadProducts } from '@/server/data';
import { CatalogView } from './CatalogView';
import { SearchParams, parseCatalogQuery } from './query';

/** Props Next.js 15 passes to a page: `params` and `searchParams` are Promises. */
export interface CatalogPageProps {
  searchParams: Promise<SearchParams>;
}

/**
 * The /catalog page, an async Server Component: it awaits the data right in
 * the component, on the server, and passes the result to a Client
 * Component. If loadProducts throws, the nearest error.tsx renders instead;
 * while it runs, loading.tsx is streamed to the browser.
 *
 * In Next.js 15 `searchParams` is a Promise. The query comes from the URL
 * (`/catalog?search=set`), so a filtered catalogue is a link you can share
 * and its first HTML is already filtered.
 */
export async function CatalogPage({ searchParams }: CatalogPageProps) {
  const [products, params] = await Promise.all([loadProducts(), searchParams]);
  const query = parseCatalogQuery(params);
  // The router keeps the page mounted when only the search params change, so
  // CatalogView would keep its old filters under a new URL. A new key per query
  // makes it start again from the URL.
  return <CatalogView key={JSON.stringify(query)} products={products} initialQuery={query} />;
}
