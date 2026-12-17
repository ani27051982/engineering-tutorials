/**
 * Service that loads the demo orders from /api/orders.json with HttpClient for
 * the dashboard.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { Order } from '../core/logic/dashboard';

/** Where the demo orders are served from (public/api is copied to the site root). */
export const ORDERS_URL = '/api/orders.json';

/** Loads the orders the dashboard summarises. */
@Injectable({ providedIn: 'root' })
export class OrderService {
  private readonly http = inject(HttpClient);

  getOrders(): Observable<Order[]> {
    return this.http.get<Order[]>(ORDERS_URL);
  }
}
