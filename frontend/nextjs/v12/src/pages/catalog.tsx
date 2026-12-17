/**
 * Catalog page whose getServerSideProps loads products on the server and
 * renders the catalogue view or an error alert.
 *
 * @author Animesh Kumar Dubey
 */
import type { GetServerSideProps } from 'next';
import Head from 'next/head';
import { CatalogView } from '@/catalog/CatalogView';
import type { Product } from '@/logic/catalog';
import { loadProducts } from '@/server/data';

/** Props: the products, or null when the server could not load them. */
export interface CatalogPageProps {
  products: Product[] | null;
}

/**
 * Runs on the server for every request (never in the browser). Its result is
 * serialised into the page as JSON and passed to the component as props.
 * A failure becomes `products: null` so the page can show a friendly message
 * instead of the generic 500 page.
 */
export const getServerSideProps: GetServerSideProps<CatalogPageProps> = async () => {
  try {
    return { props: { products: await loadProducts() } };
  } catch {
    return { props: { products: null } };
  }
};

/** /catalog: server data in, browser interactivity on top. */
export default function CatalogPage({ products }: CatalogPageProps) {
  return (
    <>
      <Head>
        <title>Catalog</title>
      </Head>
      <h1>Catalog</h1>
      {products ? <CatalogView products={products} /> : <p role="alert">Could not load products</p>}
    </>
  );
}
