/**
 * Unit tests for order.service.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { Order } from '../../src/app/core/logic/dashboard';
import { ORDERS_URL, OrderService } from '../../src/app/dashboard/order.service';
import { ORDERS } from '../support/demo-data';

describe('OrderService', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] }));

  it('GETs /api/orders.json', () => {
    const http = TestBed.inject(HttpTestingController);
    let received: Order[] = [];
    TestBed.inject(OrderService).getOrders().subscribe((o) => (received = o));
    http.expectOne({ method: 'GET', url: ORDERS_URL }).flush(ORDERS);
    expect(received).toEqual(ORDERS);
    http.verify();
  });
});
