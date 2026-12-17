/**
 * Unit tests for api.interceptor.
 *
 * @author Animesh Kumar Dubey
 */
import { HTTP_INTERCEPTORS, HttpClient, HttpContext } from '@angular/common/http';
import { HttpClientTestingModule, HttpTestingController } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { ApiInterceptor, REQUEST_LABEL, TUTORIAL_HEADER } from '../../src/app/core/api.interceptor';
import { HttpActivityService, RequestRecord } from '../../src/app/core/http-activity.service';

describe('ApiInterceptor', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let records: RequestRecord[];

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [HttpClientTestingModule],
      providers: [{ provide: HTTP_INTERCEPTORS, useClass: ApiInterceptor, multi: true }],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
    TestBed.inject(HttpActivityService).records$.subscribe((r) => (records = r));
  });

  it('adds the tutorial header to /api requests and logs them with the default label', () => {
    http.get('/api/products.json').subscribe();
    const req = backend.expectOne('/api/products.json');
    expect(req.request.headers.get(TUTORIAL_HEADER)).toBe('angular-v13');
    expect(records).toEqual([
      { method: 'GET', url: '/api/products.json', tutorialHeader: 'angular-v13', label: 'app' },
    ]);
  });

  it('reads the label from the HttpContext', () => {
    http.get('/api/orders.json', { context: new HttpContext().set(REQUEST_LABEL, 'report') }).subscribe();
    backend.expectOne('/api/orders.json');
    expect(records[0].label).toBe('report');
  });

  it('leaves other requests alone', () => {
    http.get('/assets/tutorial-badge.svg').subscribe();
    expect(backend.expectOne('/assets/tutorial-badge.svg').request.headers.has(TUTORIAL_HEADER)).toBe(false);
    expect(records).toEqual([]);
  });
});
