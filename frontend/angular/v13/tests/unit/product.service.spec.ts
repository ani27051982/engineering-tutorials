/**
 * Unit tests for product.service.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClientTestingModule, HttpTestingController } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { PRODUCTS_URL, ProductService } from '../../src/app/catalog/product.service';
import { Product } from '../../src/app/core/logic/catalog';
import { PRODUCTS } from '../support/demo-data';

describe('ProductService', () => {
  beforeEach(() => TestBed.configureTestingModule({ imports: [HttpClientTestingModule] }));

  it('GETs /api/products.json only when subscribed', () => {
    const http = TestBed.inject(HttpTestingController);
    const products$ = TestBed.inject(ProductService).getProducts();
    http.expectNone(PRODUCTS_URL);

    let received: Product[] = [];
    products$.subscribe((p) => (received = p));
    const req = http.expectOne(PRODUCTS_URL);
    expect(req.request.method).toBe('GET');
    req.flush(PRODUCTS);
    expect(received).toHaveLength(12);
    http.verify();
  });
});
