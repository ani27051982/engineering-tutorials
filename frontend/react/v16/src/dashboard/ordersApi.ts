/**
 * Defines the orders JSON URL and a fetchOrders function that loads all orders,
 * accepting an optional abort signal.
 *
 * @author Animesh Kumar Dubey
 */
import { getJson } from '../app/http';
import type { Order } from '../logic/dashboard';

/** Where the demo orders live (a static file in public/api). */
export const ORDERS_URL = '/api/orders.json';

/** Loads every order. */
export function fetchOrders(signal?: AbortSignal): Promise<Order[]> {
  return getJson<Order[]>(ORDERS_URL, signal);
}
