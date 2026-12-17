/**
 * Server-side data access: the demo "database" is two JSON files in data/.
 *
 * Only server code imports this module (getServerSideProps, API routes). It
 * uses `fs`, so importing it from a component that runs in the browser would
 * fail the build; Next.js strips it from the client bundle because the only
 * callers are inside getServerSideProps, which SWC removes from client code.
 *
 * @author Animesh Kumar Dubey
 */
import { promises as fs } from 'fs';
import path from 'path';
import type { Product } from '@/logic/catalog';
import type { Order } from '@/logic/dashboard';

/**
 * Folder holding products.json and orders.json. `next start` runs in the
 * project folder, so process.cwd() points at it; tests override it with
 * TUTORIAL_DATA_DIR to simulate a broken data source.
 */
export function dataDir(): string {
  return process.env.TUTORIAL_DATA_DIR ?? path.join(process.cwd(), 'data');
}

async function readJson<T>(file: string): Promise<T> {
  const text = await fs.readFile(path.join(dataDir(), file), 'utf8');
  return JSON.parse(text) as T;
}

/** Reads every product, as a real app would query its database. */
export function loadProducts(): Promise<Product[]> {
  return readJson<Product[]>('products.json');
}

/** Reads every order for the dashboard. */
export function loadOrders(): Promise<Order[]> {
  return readJson<Order[]>('orders.json');
}
