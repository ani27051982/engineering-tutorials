/**
 * Turns the catalogue's URL search params into a CatalogQuery.
 *
 * @author Animesh Kumar Dubey
 */
import { CatalogQuery, DEFAULT_QUERY, SORT_OPTIONS, SortKey } from '@/logic/catalog';

/** The shape Next.js gives a page's searchParams once awaited. */
export type SearchParams = Record<string, string | string[] | undefined>;

function first(value: string | string[] | undefined): string | undefined {
  return Array.isArray(value) ? value[0] : value;
}

/**
 * Reads `search`, `category` and `sort` from the URL, falling back to the
 * defaults. URL params are user input: an unknown sort is ignored rather
 * than passed on to filterProducts (which would throw).
 */
export function parseCatalogQuery(params: SearchParams): CatalogQuery {
  const sort = first(params.sort);
  const isSort = SORT_OPTIONS.some((o) => o.value === sort);
  return {
    search: first(params.search) ?? DEFAULT_QUERY.search,
    category: first(params.category) || DEFAULT_QUERY.category,
    sort: isSort ? (sort as SortKey) : DEFAULT_QUERY.sort,
  };
}
