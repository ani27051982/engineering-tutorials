/**
 * Catalog route page that sets the title metadata and re-exports the
 * CatalogPage Server Component, made dynamic by awaiting searchParams.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { CatalogPage } from '@/catalog/CatalogPage';

export const metadata: Metadata = { title: 'Catalog' };

/**
 * /catalog. The page awaits its `searchParams` Promise, which makes it
 * dynamic (rendered per request, so the products are read on every request):
 * no `export const dynamic` is needed, unlike the v13/v14 tutorials.
 */
export default CatalogPage;
