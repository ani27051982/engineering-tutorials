/**
 * Defines the orders JSON URL and a fetchOrders function that loads the order
 * list from the static demo API.
 *
 * @author Animesh Kumar Dubey
 */
import { getJson } from '../app/http';
import type { Order } from '../logic/dashboard';

/** The one place that knows where orders come from. */
export const ORDERS_URL = '/api/orders.json';

/** Loads the order list from the static demo API. */
export function fetchOrders(): Promise<Order[]> {
  return getJson<Order[]>(ORDERS_URL);
}
