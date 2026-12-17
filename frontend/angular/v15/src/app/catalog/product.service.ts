/**
 * Service that loads the demo product list from /api/products.json with
 * HttpClient.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { Product } from '../core/logic/catalog';

/** Where the demo products are served from (public/api is copied to the site root). */
export const PRODUCTS_URL = '/api/products.json';

/**
 * Loads products over HTTP. Components never call HttpClient directly: a
 * service is easy to replace in tests and keeps URLs in one place.
 */
@Injectable({ providedIn: 'root' })
export class ProductService {
  private readonly http = inject(HttpClient);

  /** A cold observable: the request is sent when someone subscribes. */
  getProducts(): Observable<Product[]> {
    return this.http.get<Product[]>(PRODUCTS_URL);
  }
}
