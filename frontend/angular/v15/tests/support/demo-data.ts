/**
 * The demo data the app serves from public/api, read from disk so tests use
 * exactly what the real app (and the Playwright suite) sees.
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'fs';
import { resolve } from 'path';

import { Product } from '../../src/app/core/logic/catalog';
import { Order } from '../../src/app/core/logic/dashboard';

function load<T>(name: string): T {
  return JSON.parse(readFileSync(resolve(process.cwd(), 'public', 'api', `${name}.json`), 'utf8')) as T;
}

/** public/api/products.json */
export const PRODUCTS: Product[] = load<Product[]>('products');
/** public/api/orders.json */
export const ORDERS: Order[] = load<Order[]>('orders');
