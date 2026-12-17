/**
 * Service that loads the demo orders from /api/orders.json with HttpClient for
 * the dashboard.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { Order } from '../core/logic/dashboard';

/** Where the demo orders are served from. */
export const ORDERS_URL = '/api/orders.json';

/** Loads the orders the dashboard summarises. */
@Injectable({ providedIn: 'root' })
export class OrderService {
  private readonly http = inject(HttpClient);

  /** GET /api/orders.json. */
  getOrders(): Observable<Order[]> {
    return this.http.get<Order[]>(ORDERS_URL);
  }
}
