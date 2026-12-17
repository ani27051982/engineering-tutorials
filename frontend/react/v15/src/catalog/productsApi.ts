import { getJson } from '../app/http';
import type { Product } from '../logic/catalog';

/** The one place that knows where products come from. */
export const PRODUCTS_URL = '/api/products.json';

/** Loads the product list from the static demo API. */
export function fetchProducts(): Promise<Product[]> {
  return getJson<Product[]>(PRODUCTS_URL);
}
