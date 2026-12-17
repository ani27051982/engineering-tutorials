/**
 * Unit tests for api.interceptor.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { apiInterceptor, TUTORIAL_HEADER } from '../../src/app/core/http/api.interceptor';
import { HttpActivityService, RequestRecord } from '../../src/app/core/http/http-activity.service';

describe('apiInterceptor (functional)', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let records: RequestRecord[];

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
    TestBed.inject(HttpActivityService).records$.subscribe((r) => (records = r));
  });

  it('adds the tutorial header to /api requests and logs them', () => {
    http.get('/api/products.json').subscribe();
    expect(backend.expectOne('/api/products.json').request.headers.get(TUTORIAL_HEADER)).toBe('angular-v15');
    expect(records).toEqual([{ method: 'GET', url: '/api/products.json', tutorialHeader: 'angular-v15' }]);
  });

  it('leaves other requests alone', () => {
    http.get('/assets/tutorial-badge.svg').subscribe();
    expect(backend.expectOne('/assets/tutorial-badge.svg').request.headers.has(TUTORIAL_HEADER)).toBe(false);
    expect(records).toEqual([]);
  });
});
