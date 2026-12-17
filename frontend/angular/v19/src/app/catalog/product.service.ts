/**
 * Service that loads the demo product list from /api/products.json with
 * HttpClient.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { Product } from '../core/logic/catalog';

/** Where the demo products are served from (public/api is copied to the site root). */
export const PRODUCTS_URL = '/api/products.json';

/** Loads the catalogue over HTTP. */
@Injectable({ providedIn: 'root' })
export class ProductService {
  private readonly http = inject(HttpClient);

  /** GET /api/products.json. Cold: nothing is sent until someone subscribes. */
  getProducts(): Observable<Product[]> {
    return this.http.get<Product[]>(PRODUCTS_URL);
  }
}
