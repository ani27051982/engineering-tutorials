/**
 * Defines the products JSON URL and a fetchProducts function that loads all
 * products, accepting an optional abort signal.
 *
 * @author Animesh Kumar Dubey
 */
import { getJson } from '../app/http';
import type { Product } from '../logic/catalog';

/** Where the demo products live (a static file in public/api). */
export const PRODUCTS_URL = '/api/products.json';

/** Loads every product. */
export function fetchProducts(signal?: AbortSignal): Promise<Product[]> {
  return getJson<Product[]>(PRODUCTS_URL, signal);
}
