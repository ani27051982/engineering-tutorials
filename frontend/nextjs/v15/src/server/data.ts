/**
 * Server-side data access: the demo "database" is two JSON files in data/.
 *
 * Only Server Components and route handlers import this module. The
 * `server-only` import turns a mistake into a build error: if a 'use client'
 * component ever imported this file, `next build` fails instead of trying to
 * bundle `fs` for the browser.
 *
 * @author Animesh Kumar Dubey
 */
import 'server-only';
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
