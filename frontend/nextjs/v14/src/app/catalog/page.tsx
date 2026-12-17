/**
 * Catalog route page that sets the title metadata, forces dynamic rendering and
 * re-exports the CatalogPage Server Component.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { CatalogPage } from '@/catalog/CatalogPage';

export const metadata: Metadata = { title: 'Catalog' };

/**
 * Read the products on every request, like a database query (otherwise the
 * page would be prerendered once at build time, since it uses no cookies or
 * headers). Route segment config must be written in the page file itself.
 */
export const dynamic = 'force-dynamic';

export default CatalogPage;
