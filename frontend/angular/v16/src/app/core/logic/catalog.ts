/**
 * Product catalogue: search, category filter and sort.
 *
 * Generated from frontend/shared/logic: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */

export interface Product {
  id: number;
  name: string;
  category: string;
  priceCents: number;
  stock: number;
  /** Rating times ten (47 means 4.7), so it stays an integer. */
  rating: number;
}

export type SortKey = 'name' | 'price-asc' | 'price-desc';

export interface CatalogQuery {
  search: string;
  /** 'all' or one category name. */
  category: string;
  sort: SortKey;
}

export const SORT_OPTIONS: { value: SortKey; label: string }[] = [
  { value: 'name', label: 'Name' },
  { value: 'price-asc', label: 'Price: low to high' },
  { value: 'price-desc', label: 'Price: high to low' },
];

export const DEFAULT_QUERY: CatalogQuery = { search: '', category: 'all', sort: 'name' };

/**
 * Plain `<` on lower-cased names instead of localeCompare: localeCompare
 * orders punctuation differently between ICU versions, and the regression
 * fixtures must be identical in every runtime.
 */
function byName(a: Product, b: Product): number {
  const x = a.name.toLowerCase();
  const y = b.name.toLowerCase();
  return x < y ? -1 : x > y ? 1 : 0;
}

export function filterProducts(products: Product[], query: CatalogQuery): Product[] {
  const needle = query.search.trim().toLowerCase();
  const matches = products.filter(
    (p) => p.name.toLowerCase().includes(needle) && (query.category === 'all' || p.category === query.category),
  );
  switch (query.sort) {
    case 'name':
      return matches.sort(byName);
    case 'price-asc':
      return matches.sort((a, b) => a.priceCents - b.priceCents || byName(a, b));
    case 'price-desc':
      return matches.sort((a, b) => b.priceCents - a.priceCents || byName(a, b));
    default:
      throw new Error(`Unknown sort ${query.sort as string}`);
  }
}

/** Distinct categories, sorted A to Z. */
export function categories(products: Product[]): string[] {
  return Array.from(new Set(products.map((p) => p.category))).sort();
}
